package br.ferro.ticket.catalog.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import br.ferro.ticket.catalog.app.dto.TipoIngressoRequestDTO;
import br.ferro.ticket.catalog.app.mapper.EventoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.config.CacheConstants;
import br.ferro.ticket.catalog.infra.config.VersaoCache;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.math.BigDecimal;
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

// Usa Postgres e Redis descartáveis (Testcontainers, precisa do Docker aberto).
//
// As mesmas ordens do CacheComErroConcorrenciaTest, agora contra o EventoService. Lá o teste
// passa porque o defeito acontece; aqui passa porque não acontece.
@SpringBootTest
@org.springframework.context.annotation.Import({
  br.ferro.ticket.catalog.PostgresDescartavel.class,
  br.ferro.ticket.catalog.RedisDescartavel.class
})
class CacheConcorrenciaTest {

  private static final long ESPERA_SEGUNDOS = 10;

  @Autowired private EventoService eventoService;
  @Autowired private TipoIngressoService tipoIngressoService;
  @Autowired private CacheManager cacheManager;
  @Autowired private VersaoCache versaoCache;
  @Autowired private EventoRepository eventoRepository;
  @Autowired private TransactionTemplate transactionTemplate;

  // O leitor pausa aqui: o mapper roda depois do SELECT e antes do SET no cache.
  @MockitoSpyBean private EventoMapper eventoMapper;

  // Evita gravar bilhetes na outbox (e publicar no Kafka) por causa deste teste.
  @MockitoBean private OutboxPublisher outboxPublisher;

  private UUID eventoId;

  @BeforeEach
  void criarEvento() {
    eventoId = eventoRepository.save(novoEvento("Teste de cache")).getId();
    versaoCache.invalidarEventoELista(eventoId); // o save direto não passa pelo service
  }

  @AfterEach
  void limpar() {
    eventoRepository.deleteById(eventoId);
    versaoCache.invalidarEventoELista(eventoId);
  }

  private static Evento novoEvento(String nome) {
    return Evento.builder()
        .nome(nome)
        .dataHora(LocalDateTime.now().plusDays(30))
        .local("Laboratório")
        .build();
  }

  private boolean existeNoCache(String chave) {
    return cacheManager.getCache(CacheConstants.CACHE_EVENTO).get(chave) != null;
  }

  // O que a PRÓXIMA leitura encontraria: a chave da versão atual.
  private boolean proximaLeituraAchaNoCache() {
    return existeNoCache(versaoCache.chaveDoEvento(eventoId));
  }

  // O SET é assíncrono: espera (até 2 s) a chave aparecer no Redis.
  private void aguardarNoCache(String chave) {
    long inicio = System.nanoTime();
    while (!existeNoCache(chave) && System.nanoTime() - inicio < TimeUnit.SECONDS.toNanos(2)) {
      Thread.onSpinWait();
    }
  }

  // Faz a 1ª chamada do mapper (a do leitor) parar até o teste liberar.
  private void pausarPrimeiraLeitura(CountDownLatch leitorLeuOBanco, CountDownLatch liberarLeitor) {
    AtomicBoolean pausarSoUmaVez = new AtomicBoolean(true);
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
  }

  @Test
  @DisplayName("Não deve entregar o evento removido quando a leitura termina depois da invalidação")
  void buscarEventoPorId_shouldNotServeRemovedEvent_whenReadFinishesAfterRemoval()
      throws Exception {
    // Arrange
    CountDownLatch leitorLeuOBanco = new CountDownLatch(1);
    CountDownLatch liberarLeitor = new CountDownLatch(1);
    String chaveAntiga = versaoCache.chaveDoEvento(eventoId);
    pausarPrimeiraLeitura(leitorLeuOBanco, liberarLeitor);

    // Act — o leitor lê o banco e para; a remoção acontece; o leitor grava a leitura velha
    CompletableFuture<Object> leitorA =
        CompletableFuture.supplyAsync(() -> eventoService.buscarEventoPorId(eventoId));
    assertThat(leitorLeuOBanco.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS)).isTrue();
    eventoService.removerEvento(eventoId);
    liberarLeitor.countDown();
    leitorA.get(ESPERA_SEGUNDOS, TimeUnit.SECONDS);
    aguardarNoCache(chaveAntiga);

    // Assert — a cópia velha foi gravada, mas numa chave que ninguém mais lê
    System.out.printf(
        "%n[LAB] corrigido: chaveAntiga=%b chaveAtual=%b%n",
        existeNoCache(chaveAntiga), proximaLeituraAchaNoCache());
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
    assertThat(existeNoCache(chaveAntiga)).as("o leitor atrasado gravou").isTrue();
    assertThat(proximaLeituraAchaNoCache()).as("ninguém recebe o evento removido").isFalse();
  }

  @Test
  @DisplayName("Não deve listar o evento removido quando a listagem termina depois da invalidação")
  void listarEventos_shouldNotListRemovedEvent_whenReadFinishesAfterRemoval() throws Exception {
    // Arrange
    CountDownLatch leitorLeuOBanco = new CountDownLatch(1);
    CountDownLatch liberarLeitor = new CountDownLatch(1);
    pausarPrimeiraLeitura(leitorLeuOBanco, liberarLeitor);

    // Act
    CompletableFuture<Object> leitorA =
        CompletableFuture.supplyAsync(() -> eventoService.listarEventos());
    assertThat(leitorLeuOBanco.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS)).isTrue();
    eventoService.removerEvento(eventoId);
    liberarLeitor.countDown();
    leitorA.get(ESPERA_SEGUNDOS, TimeUnit.SECONDS);

    // Assert
    assertThat(eventoService.listarEventos().stream().map(evento -> evento.id()).toList())
        .doesNotContain(eventoId);
  }

  @Test
  @DisplayName("Deve mostrar o ingresso novo quando o evento já estava no cache")
  void buscarEventoPorId_shouldShowNewTicketType_whenEventWasCached() {
    // Arrange — o evento entra no cache sem ingressos
    String chaveAntiga = versaoCache.chaveDoEvento(eventoId);
    eventoService.buscarEventoPorId(eventoId);
    aguardarNoCache(chaveAntiga);

    // Act
    tipoIngressoService.adicionar(
        eventoId, new TipoIngressoRequestDTO("Pista", new BigDecimal("50.00"), 10));

    // Assert
    assertThat(eventoService.buscarEventoPorId(eventoId).tiposIngresso()).hasSize(1);
  }

  @Test
  @DisplayName("Não deve entregar o evento removido quando outro o lê antes do commit")
  void removerEvento_shouldNotServeRemovedEvent_whenReadHappensBeforeCommit() {
    // Arrange
    String chaveAntiga = versaoCache.chaveDoEvento(eventoId);

    // Act — uma transação "de fora" envolve a remoção, então o commit fica para o final dela
    transactionTemplate.executeWithoutResult(
        status -> {
          eventoService.removerEvento(eventoId);
          // Outra requisição ainda enxerga o evento no banco e o grava no cache
          CompletableFuture.supplyAsync(() -> eventoService.buscarEventoPorId(eventoId)).join();
          aguardarNoCache(chaveAntiga);
          assertThat(versaoCache.chaveDoEvento(eventoId))
              .as("a versão só muda no commit")
              .isEqualTo(chaveAntiga);
        });

    // Assert
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
    assertThat(proximaLeituraAchaNoCache()).isFalse();
  }

  @Test
  @DisplayName("Não deve gravar no cache um evento que nunca existiu quando há rollback")
  void buscarEventoPorId_shouldNotCacheUnsavedEvent_whenTransactionRollsBack() {
    // Arrange — este teste cria o próprio evento
    eventoRepository.deleteById(eventoId);

    // Act — cria e busca o evento dentro de uma transação que termina em rollback
    eventoId =
        transactionTemplate.execute(
            status -> {
              Evento novo = eventoRepository.saveAndFlush(novoEvento("Evento que nunca existiu"));
              eventoService.buscarEventoPorId(novo.getId()); // a gravação fica agendada
              status.setRollbackOnly();
              return novo.getId();
            });

    // Assert — dá ao Redis o mesmo prazo que uma gravação teria para aparecer
    aguardarNoCache(versaoCache.chaveDoEvento(eventoId));
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
    assertThat(proximaLeituraAchaNoCache()).isFalse();
  }
}
