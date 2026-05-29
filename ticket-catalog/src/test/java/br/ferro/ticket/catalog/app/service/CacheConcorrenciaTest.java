package br.ferro.ticket.catalog.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import br.ferro.ticket.catalog.app.mapper.EventoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.config.CacheConstants;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

// Usa Postgres e Redis locais (make infra-up), como os demais testes @SpringBootTest do catálogo.
//
// Reproduz, com a ordem forçada por travas, a corrida do capítulo 3 do caderno: um leitor lê o
// banco ANTES da remoção, mas grava no cache DEPOIS da invalidação, e ressuscita o evento.
@SpringBootTest
class CacheConcorrenciaTest {

  private static final long ESPERA_SEGUNDOS = 10;

  @Autowired private EventoService eventoService;
  @Autowired private CacheManager cacheManager;

  @Autowired private EventoRepository eventoRepository;
  @Autowired private TransactionTemplate transactionTemplate;

  // O leitor pausa aqui: o mapper roda depois do SELECT e antes do SET no cache.
  @MockitoSpyBean private EventoMapper eventoMapper;

  // Evita gravar bilhetes na outbox (e publicar no Kafka) por causa deste teste.
  @MockitoBean private OutboxPublisher outboxPublisher;

  private UUID eventoId;

  @BeforeEach
  void criarEvento() {
    Evento evento =
        eventoRepository.save(
            Evento.builder()
                .nome("Teste de cache concorrente")
                .dataHora(LocalDateTime.now().plusDays(30))
                .local("Laboratório")
                .build());
    eventoId = evento.getId();
    cacheManager.getCache(CacheConstants.CACHE_EVENTO).evict(eventoId);
  }


  @AfterEach
  void limpar() {
    cacheManager.getCache(CacheConstants.CACHE_EVENTO).evict(eventoId);
    eventoRepository.deleteById(eventoId);
  }

  private boolean estaNoCache() {
    return cacheManager.getCache(CacheConstants.CACHE_EVENTO).get(eventoId) != null;
  }

  // Espera (até 2 s) a chave aparecer e devolve quantos ms levou.
  private long aguardarNoCache() {
    long inicio = System.nanoTime();
    while (!estaNoCache() && System.nanoTime() - inicio < TimeUnit.SECONDS.toNanos(2)) {
      Thread.onSpinWait();
    }
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicio);
  }

  // Espera (até 2 s) a chave sumir do cache.
  private void aguardarForaDoCache() {
    long inicio = System.nanoTime();
    while (estaNoCache() && System.nanoTime() - inicio < TimeUnit.SECONDS.toNanos(2)) {
      Thread.onSpinWait();
    }
  }

  @Test
  @DisplayName("Deve limpar o cache quando o evento é removido depois de a leitura terminar")
  void removerEvento_shouldEvictCache_whenReadHasAlreadyFinished() throws Exception {
    // Arrange — leitura completa: o evento entra no cache
    eventoService.buscarEventoPorId(eventoId);
    aguardarNoCache(); // o SET só fica visível no Redis alguns ms depois da volta do método
    assertThat(estaNoCache()).isTrue();

    // Act
    eventoService.removerEvento(eventoId);

    // Assert — sem corrida, a invalidação funciona (controle do teste abaixo)
    assertThat(cacheManager.getCache(CacheConstants.CACHE_EVENTO).get(eventoId)).isNull();
  }

  @Test
  @DisplayName(
      "Deve manter no cache um evento já removido quando a leitura termina depois da invalidação")
  void buscarEventoPorId_shouldKeepRemovedEventInCache_whenReadFinishesAfterEvict()
      throws Exception {
    // Arrange
    // Duas travas para as threads "conversarem". Cada uma abre com um único countDown().
    CountDownLatch leitorLeuOBanco = new CountDownLatch(1); // leitor avisa: "já li e parei"
    CountDownLatch liberarLeitor = new CountDownLatch(1); // teste avisa: "pode continuar"
    // Só a 1ª chamada ao mapper (a do leitor) pausa. Se a remoção também pausasse, travaria.
    AtomicBoolean pausarSoUmaVez = new AtomicBoolean(true);

    // Intercepta o mapper: ele roda DEPOIS de ler o banco e ANTES de gravar no cache.
    doAnswer(
            invocacao -> {
              // Chama o mapper de verdade: "leitura" é o evento que ainda existia no banco
              Object leitura = invocacao.callRealMethod();
              // getAndSet devolve o valor atual e troca para false: só entra na 1ª vez
              if (pausarSoUmaVez.getAndSet(false)) {
                leitorLeuOBanco.countDown(); // destrava a thread principal
                liberarLeitor.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS); // leitor para aqui
              }
              return leitura; // só é entregue depois que o leitor for liberado
            })
        .when(eventoMapper)
        .toResponseDTO(any());

    // Act
    // 1. O leitor roda em OUTRA thread; a principal continua sem esperar por ele.
    CompletableFuture<Object> leitorA =
        CompletableFuture.supplyAsync(() -> eventoService.buscarEventoPorId(eventoId));

    // 2. A principal espera o leitor parar. true = ele avisou; false = estourou o tempo.
    boolean leitorPausou = leitorLeuOBanco.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS);
    if (!leitorPausou && leitorA.isDone()) {
      leitorA.get(); // o leitor terminou sem pausar: propaga a exceção dele, se houve
    }
    assertThat(leitorPausou).as("o leitor deveria pausar depois de ler o banco").isTrue();

    // 3. Com o leitor parado, a principal apaga do banco e invalida o cache.
    eventoService.removerEvento(eventoId);

    // 4. Libera o leitor: o @Cacheable grava no cache a leitura velha, DEPOIS da invalidação.
    liberarLeitor.countDown();
    leitorA.get(ESPERA_SEGUNDOS, TimeUnit.SECONDS); // espera o leitor terminar

    // Assert — o banco não tem mais o evento, mas o cache o devolve (este é o DEFEITO)
    boolean existeNoBanco = eventoRepository.existsById(eventoId);
    aguardarNoCache(); // a gravação do leitor só fica visível no Redis alguns ms depois
    boolean existeNoCache = estaNoCache();
    System.out.printf("%n[LAB] existeNoBanco=%b existeNoCache=%b%n", existeNoBanco, existeNoCache);

    assertThat(existeNoBanco).as("o evento foi removido do banco").isFalse();
    // Quando o defeito for corrigido, inverta esta asserção para isFalse().
    assertThat(existeNoCache).as("o cache ainda guarda o evento removido").isTrue();
  }

  @Test
  @DisplayName(
      "Deve manter no cache um evento já removido quando o cache é apagado antes do commit")
  void removerEvento_shouldKeepRemovedEventInCache_whenEvictHappensBeforeCommit()
      throws Exception {
    // Arrange — o evento está no cache
    eventoService.buscarEventoPorId(eventoId);
    aguardarNoCache();

    // Act — uma transação "de fora" envolve a remoção, então o commit fica para o final dela
    transactionTemplate.executeWithoutResult(
        status -> {
          eventoService.removerEvento(eventoId); // o cache já é apagado aqui, SEM commit
          aguardarForaDoCache();
          System.out.println("[LAB1] apagou cedo, removeu sem commit: cache=" + estaNoCache());
          assertThat(estaNoCache()).as("apagado antes do commit").isFalse();

          // Outro usuário (outra thread, outra transação) ainda enxerga o evento no banco
          // e o grava de volta no cache
          CompletableFuture.supplyAsync(() -> eventoService.buscarEventoPorId(eventoId)).join();
          aguardarNoCache();
          System.out.println("[LAB1] apagou cedo, outro usuário buscou: cache=" + estaNoCache());
        }); // COMMIT: só agora o evento sai do banco

    // Assert — o banco não tem mais o evento, mas o cache o devolve (este é o DEFEITO)
    aguardarNoCache();
    System.out.println(
        "[LAB1] apagou cedo, depois do commit: banco="
            + eventoRepository.existsById(eventoId)
            + " cache="
            + estaNoCache());
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
    assertThat(estaNoCache()).as("o cache guarda o evento removido").isTrue();
  }

  @Test
  @DisplayName(
      "Deve manter no cache um evento que nunca existiu quando o cache é gravado antes do rollback")
  void buscarEventoPorId_shouldKeepUnsavedEventInCache_whenTransactionRollsBack()
      throws Exception {
    // Arrange — este teste cria o próprio evento; o do @BeforeEach não é usado
    eventoRepository.deleteById(eventoId);

    // Act — cria e busca o evento dentro de uma transação que termina em rollback
    UUID idDoNovo =
        transactionTemplate.execute(
            status -> {
              Evento novo =
                  eventoRepository.saveAndFlush(
                      Evento.builder()
                          .nome("Evento que nunca existiu")
                          .dataHora(LocalDateTime.now().plusDays(30))
                          .local("Laboratório")
                          .build());
              eventoService.buscarEventoPorId(novo.getId()); // grava no cache SEM commit
              eventoId = novo.getId();
              aguardarNoCache();
              System.out.println("[LAB] gravou cedo, antes do rollback: cache=" + estaNoCache());
              status.setRollbackOnly(); // algo deu errado: o banco desfaz tudo
              return novo.getId();
            });

    // Assert — o evento nunca foi salvo, mas o cache o devolve (este é o DEFEITO)
    eventoId = idDoNovo;
    aguardarNoCache();
    System.out.println(
        "[LAB] gravou cedo, depois do rollback: banco="
            + eventoRepository.existsById(eventoId)
            + " cache="
            + estaNoCache());
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
    assertThat(estaNoCache()).as("o cache guarda um evento que nunca existiu").isTrue();
  }
}
