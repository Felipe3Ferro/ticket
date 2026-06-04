package br.ferro.ticket.catalog.app.service;

import static br.ferro.ticket.catalog.infra.config.CacheComErroConfig.CACHE_EVENTO_COM_ERRO;
import static br.ferro.ticket.catalog.infra.config.CacheComErroConfig.CACHE_MANAGER_COM_ERRO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import br.ferro.ticket.catalog.app.mapper.EventoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

// Usa Postgres e Redis descartáveis (Testcontainers, precisa do Docker aberto).
//
// Reproduz, com a ordem forçada por travas, a corrida do capítulo 3 do caderno: um leitor lê o
// banco ANTES da remoção, mas grava no cache DEPOIS da invalidação, e ressuscita o evento.
@SpringBootTest
@org.springframework.context.annotation.Import({
  br.ferro.ticket.catalog.PostgresDescartavel.class,
  br.ferro.ticket.catalog.RedisDescartavel.class
})
class CacheComErroConcorrenciaTest {

  private static final long ESPERA_SEGUNDOS = 10;

  @Autowired private EventoServiceComErro eventoService;

  @Autowired
  @Qualifier(CACHE_MANAGER_COM_ERRO)
  private CacheManager cacheManager;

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
    cacheManager.getCache(CACHE_EVENTO_COM_ERRO).evict(eventoId);
  }

  @AfterEach
  void limpar() {
    cacheManager.getCache(CACHE_EVENTO_COM_ERRO).evict(eventoId);
    eventoRepository.deleteById(eventoId);
  }

  private boolean estaNoCache() {
    return cacheManager.getCache(CACHE_EVENTO_COM_ERRO).get(eventoId) != null;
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
    assertThat(cacheManager.getCache(CACHE_EVENTO_COM_ERRO).get(eventoId)).isNull();
  }

  @Test
  @DisplayName(
      "Deve manter no cache um evento já removido quando a leitura termina depois da invalidação")
  void buscarEventoPorId_shouldKeepRemovedEventInCache_whenReadFinishesAfterEvict()
      throws Exception {
    CountDownLatch leitorLeuOBanco = new CountDownLatch(1);
    CountDownLatch liberarLeitor = new CountDownLatch(1);
    AtomicBoolean pausarSoUmaVez = new AtomicBoolean(true);

    // O mapper roda depois do SELECT e antes do SET: só o leitor (1ª chamada) pausa ali
    doAnswer(
            invocacao -> {
              Object leitura = invocacao.callRealMethod();
              if (pausarSoUmaVez.getAndSet(false)) {
                leitorLeuOBanco.countDown();
                liberarLeitor.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS);
              }
              return leitura;
            })
        .when(eventoMapper)
        .toResponseDTO(any());

    var leitor = CompletableFuture.supplyAsync(() -> eventoService.buscarEventoPorId(eventoId));
    assertThat(leitorLeuOBanco.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS)).isTrue(); // leu e parou
    eventoService.removerEvento(eventoId); // apaga e invalida com o leitor parado
    liberarLeitor.countDown(); // o leitor grava no cache a leitura velha
    leitor.get(ESPERA_SEGUNDOS, TimeUnit.SECONDS);

    aguardarNoCache();
    boolean existeNoBanco = eventoRepository.existsById(eventoId);
    System.out.printf("%n[LAB] existeNoBanco=%b existeNoCache=%b%n", existeNoBanco, estaNoCache());
    assertThat(existeNoBanco).isFalse();
    assertThat(estaNoCache()).as("o cache guarda o evento removido").isTrue(); // o DEFEITO
  }

  @Test
  @DisplayName(
      "Deve deixar no cache um evento removido quando vários leitores disputam com a remoção")
  void buscarEventoPorId_shouldKeepRemovedEventInCache_whenManyReadersRaceWithRemoval()
      throws Exception {
    // Sem travas nem spy. Cada rodada usa um evento novo: 8 leitores em laço e 1 remoção
    for (int rodada = 1; rodada <= 500; rodada++) {
      UUID id =
          eventoRepository
              .save(
                  Evento.builder()
                      .nome("Orgânico")
                      .dataHora(LocalDateTime.now().plusDays(30))
                      .local("Laboratório")
                      .build())
              .getId();
      // Os leitores não param até a remoção terminar, como num pico de acesso
      AtomicBoolean removido = new AtomicBoolean();
      Runnable lerAteRemover =
          () -> {
            while (!removido.get()) {
              eventoService.buscarEventoPorId(id);
            }
          };
      var leitores =
          Stream.generate(() -> CompletableFuture.runAsync(lerAteRemover)).limit(8).toList();
      Thread.sleep(rodada % 6); // varia o momento da remoção
      try {
        eventoService.removerEvento(id);
      } finally {
        removido.set(true);
      }
      // Um leitor pode terminar com "não encontrado": é o esperado depois da remoção
      leitores.forEach(leitor -> leitor.handle((ok, jaRemovido) -> null).join());
      Thread.sleep(100); // o SET no Redis é assíncrono

      if (cacheManager.getCache(CACHE_EVENTO_COM_ERRO).get(id) != null) {
        System.out.println("[LAB] orgânico: cache sujo na rodada " + rodada);
        cacheManager.getCache(CACHE_EVENTO_COM_ERRO).evict(id);
        return; // o defeito apareceu
      }
    }
    throw new AssertionError("a corrida não aconteceu em 500 rodadas");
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
