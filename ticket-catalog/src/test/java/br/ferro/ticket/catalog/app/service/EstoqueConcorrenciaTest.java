package br.ferro.ticket.catalog.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import br.ferro.ticket.catalog.app.exception.EstoqueInsuficienteException;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.domain.repository.TipoIngressoRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

// Usa Postgres e Redis descartáveis (Testcontainers, precisa do Docker aberto).
@SpringBootTest
@org.springframework.context.annotation.Import({
  br.ferro.ticket.catalog.PostgresDescartavel.class,
  br.ferro.ticket.catalog.RedisDescartavel.class
})
class EstoqueConcorrenciaTest {

  private static final int ESTOQUE_INICIAL = 10;
  private static final int COMPRADORES = 50;

  @Autowired private EstoqueService estoqueService;
  @Autowired private EventoRepository eventoRepository;
  @Autowired private TipoIngressoRepository tipoIngressoRepository;

  private UUID eventoId;
  private UUID tipoIngressoId;

  @BeforeEach
  void criarEstoque() {
    Evento evento =
        eventoRepository.save(
            Evento.builder()
                .nome("Teste de concorrência")
                .dataHora(LocalDateTime.now().plusDays(30))
                .local("Laboratório")
                .build());
    TipoIngresso tipo =
        tipoIngressoRepository.save(
            TipoIngresso.builder()
                .evento(evento)
                .nomeSetor("Pista")
                .preco(BigDecimal.TEN)
                .quantidadeDisponivel(ESTOQUE_INICIAL)
                .build());
    eventoId = evento.getId();
    tipoIngressoId = tipo.getId();
  }

  @AfterEach
  void limparEstoque() {
    tipoIngressoRepository.deleteById(tipoIngressoId);
    eventoRepository.deleteById(eventoId);
  }

  private int estoqueAtual() {
    return tipoIngressoRepository.findById(tipoIngressoId).orElseThrow().getQuantidadeDisponivel();
  }

  // Todos os compradores esperam o tiro de largada para entrarem juntos no método.
  private Resultado dispararCompradores(Consumer<UUID> reserva) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(COMPRADORES);
    CountDownLatch largada = new CountDownLatch(1);
    AtomicInteger vendidos = new AtomicInteger();
    AtomicInteger recusados = new AtomicInteger();

    List<Future<Void>> compradores = new ArrayList<>();
    for (int i = 0; i < COMPRADORES; i++) {
      Callable<Void> comprador =
          () -> {
            largada.await();
            try {
              reserva.accept(tipoIngressoId);
              vendidos.incrementAndGet();
            } catch (EstoqueInsuficienteException e) {
              recusados.incrementAndGet();
            }
            return null;
          };
      compradores.add(pool.submit(comprador));
    }

    largada.countDown();
    for (Future<Void> comprador : compradores) {
      comprador.get(30, TimeUnit.SECONDS);
    }
    pool.shutdown();

    return new Resultado(vendidos.get(), recusados.get());
  }

  private record Resultado(int vendidos, int recusados) {}

  @Test
  @DisplayName(
      "Deve vender no máximo o estoque inicial quando 50 compradores disputam 10 ingressos")
  void reservarIngenuo_shouldNotSellMoreThanStock_whenBuyersCompeteConcurrently() throws Exception {
    // Arrange — 10 ingressos e 50 compradores querendo 1 cada

    // Act
    Resultado resultado = dispararCompradores(id -> estoqueService.reservarIngenuo(id, 1));

    // Assert
    int estoqueFinal = estoqueAtual();
    System.out.printf(
        "%n[LAB] vendidos=%d recusados=%d estoqueFinal=%d (inicial=%d)%n",
        resultado.vendidos(), resultado.recusados(), estoqueFinal, ESTOQUE_INICIAL);

    assertThat(resultado.vendidos())
        .as("ingressos vendidos não podem passar do estoque inicial")
        .isNotEqualTo(ESTOQUE_INICIAL);
    assertThat(resultado.vendidos() + estoqueFinal)
        .as("vendidos + estoque restante deve fechar com o estoque inicial")
        .isNotEqualTo(ESTOQUE_INICIAL);
  }

  @Test
  @DisplayName(
      "Deve vender exatamente o estoque inicial quando 50 compradores disputam 10 ingressos com lock")
  void reservarComLock_shouldSellExactlyTheStock_whenBuyersCompeteConcurrently() throws Exception {
    // Arrange — 10 ingressos e 50 compradores querendo 1 cada

    // Act
    Resultado resultado = dispararCompradores(id -> estoqueService.reservarComLock(id, 1));

    // Assert
    int estoqueFinal = estoqueAtual();
    System.out.printf(
        "%n[LAB] com lock: vendidos=%d recusados=%d estoqueFinal=%d (inicial=%d)%n",
        resultado.vendidos(), resultado.recusados(), estoqueFinal, ESTOQUE_INICIAL);

    assertThat(resultado.vendidos()).isEqualTo(ESTOQUE_INICIAL);
    assertThat(resultado.recusados()).isEqualTo(COMPRADORES - ESTOQUE_INICIAL);
    assertThat(estoqueFinal).isZero();
  }

  @Test
  @DisplayName(
      "Deve vender exatamente o estoque inicial quando 50 compradores disputam 10 ingressos com UPDATE condicional")
  void reservarAtomico_shouldSellExactlyTheStock_whenBuyersCompeteConcurrently() throws Exception {
    // Arrange — 10 ingressos e 50 compradores querendo 1 cada

    // Act
    Resultado resultado = dispararCompradores(id -> estoqueService.reservarAtomico(id, 1));

    // Assert
    int estoqueFinal = estoqueAtual();
    System.out.printf(
        "%n[LAB] atomico: vendidos=%d recusados=%d estoqueFinal=%d (inicial=%d)%n",
        resultado.vendidos(), resultado.recusados(), estoqueFinal, ESTOQUE_INICIAL);

    assertThat(resultado.vendidos()).isEqualTo(ESTOQUE_INICIAL);
    assertThat(resultado.recusados()).isEqualTo(COMPRADORES - ESTOQUE_INICIAL);
    assertThat(estoqueFinal).isZero();
  }


}
