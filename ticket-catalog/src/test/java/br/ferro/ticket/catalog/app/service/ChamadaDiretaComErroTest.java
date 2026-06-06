package br.ferro.ticket.catalog.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// ⚠️ Com erro de propósito (capítulo 5 do caderno): o catálogo avisa o pedidos por HTTP e espera a
// resposta. O banco é um Postgres descartável (Testcontainers); o "pedidos" é um servidor HTTP
// falso criado pelo teste.
@SpringBootTest
@org.springframework.context.annotation.Import({
  br.ferro.ticket.catalog.PostgresDescartavel.class,
  br.ferro.ticket.catalog.RedisDescartavel.class
})
class ChamadaDiretaComErroTest {

  private static final long LENTIDAO_MS = 2000;

  @Autowired private EventoRepository eventoRepository;
  @Autowired private PlatformTransactionManager transactionManager;

  private HttpServer pedidos;
  private volatile long atrasoMs;
  private UUID eventoId;

  @BeforeEach
  void subirPedidos() throws IOException {
    pedidos = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    pedidos.createContext(
        "/",
        troca -> {
          try {
            Thread.sleep(atrasoMs);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          troca.sendResponseHeaders(200, -1);
          troca.close();
        });
    pedidos.start();
  }

  @AfterEach
  void limpar() {
    pedidos.stop(0);
    if (eventoId != null && eventoRepository.existsById(eventoId)) {
      eventoRepository.deleteById(eventoId);
    }
  }

  // O DEFEITO está aqui: a chamada ao outro serviço fica no caminho da criação do evento.
  private void criarEvento(URI urlDoPedidos) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              eventoId =
                  eventoRepository
                      .saveAndFlush(
                          Evento.builder()
                              .nome("Teste de chamada direta")
                              .dataHora(LocalDateTime.now().plusDays(30))
                              .local("Laboratório")
                              .build())
                      .getId();
              chamarApiDePedidos(urlDoPedidos);
            });
  }

  private void chamarApiDePedidos(URI url) {
    HttpRequest pedido =
        HttpRequest.newBuilder(url)
            .timeout(Duration.ofSeconds(10))
            .POST(BodyPublishers.noBody())
            .build();
    try (HttpClient cliente = HttpClient.newHttpClient()) {
      cliente.send(pedido, BodyHandlers.discarding());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private URI urlDaApiDePedidos() {
    return URI.create("http://127.0.0.1:" + pedidos.getAddress().getPort());
  }

  @Test
  @DisplayName("Deve criar o evento quando o pedidos está no ar")
  void criarEvento_shouldSave_whenOrdersIsUp() {
    // Act
    criarEvento(urlDaApiDePedidos());

    // Assert
    assertThat(eventoRepository.existsById(eventoId)).isTrue();
  }

  @Test
  @DisplayName("Deve perder o evento quando o pedidos está fora do ar")
  void criarEvento_shouldLoseEvent_whenOrdersIsDown() {
    // Arrange — guarda o endereço e desliga o pedidos
    URI endereco = urlDaApiDePedidos();
    pedidos.stop(0);

    // Act & Assert — o INSERT funcionou, a chamada falhou e levou o INSERT junto
    assertThatThrownBy(() -> criarEvento(endereco)).isInstanceOf(UncheckedIOException.class);
    assertThat(eventoId).isNotNull();
    boolean existeNoBanco = eventoRepository.existsById(eventoId);
    System.out.println("[LAB] pedidos fora do ar: existeNoBanco=" + existeNoBanco);
    assertThat(existeNoBanco).isFalse();
  }

  @Test
  @DisplayName("Deve demorar para criar o evento quando o pedidos está lento")
  void criarEvento_shouldBeSlow_whenOrdersIsSlow() {
    // Arrange
    atrasoMs = LENTIDAO_MS;
    long inicio = System.nanoTime();

    // Act
    criarEvento(urlDaApiDePedidos());

    // Assert — o catálogo está saudável, mas respondeu no tempo do pedidos
    long duracaoMs = Duration.ofNanos(System.nanoTime() - inicio).toMillis();
    System.out.println("[LAB] pedidos lento: criar o evento levou " + duracaoMs + " ms");
    assertThat(duracaoMs).isGreaterThanOrEqualTo(LENTIDAO_MS);
  }
}
