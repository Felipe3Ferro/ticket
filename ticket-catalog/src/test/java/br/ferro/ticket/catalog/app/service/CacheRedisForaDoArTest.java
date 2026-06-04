package br.ferro.ticket.catalog.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

// Simula o Redis fora do ar apontando para uma porta onde ninguém escuta. Só o Postgres sobe
// (descartável, via Testcontainers).
@SpringBootTest(properties = "spring.data.redis.port=1")
@org.springframework.context.annotation.Import(br.ferro.ticket.catalog.PostgresDescartavel.class)
class CacheRedisForaDoArTest {

  @Autowired private EventoServiceComErro eventoServiceComErro;
  @Autowired private EventoService eventoService;
  @Autowired private EventoRepository eventoRepository;

  @MockitoBean private OutboxPublisher outboxPublisher;

  private UUID eventoId;

  @BeforeEach
  void criarEvento() {
    eventoId =
        eventoRepository
            .save(
                Evento.builder()
                    .nome("Teste de Redis fora do ar")
                    .dataHora(LocalDateTime.now().plusDays(30))
                    .local("Laboratório")
                    .build())
            .getId();
  }

  @AfterEach
  void limpar() {
    eventoRepository.deleteById(eventoId);
  }

  @Test
  @DisplayName("Deve falhar a leitura com erro quando o Redis está fora do ar")
  void buscarEventoPorIdComErro_shouldFail_whenRedisIsDown() {
    // Act & Assert — o evento está no banco, mas a leitura quebra (este é o DEFEITO)
    assertThatThrownBy(() -> eventoServiceComErro.buscarEventoPorId(eventoId))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  @DisplayName("Deve ler do banco quando o Redis está fora do ar")
  void buscarEventoPorId_shouldReadFromDatabase_whenRedisIsDown() {
    // Act & Assert
    assertThat(eventoService.buscarEventoPorId(eventoId).id()).isEqualTo(eventoId);
  }

  @Test
  @DisplayName("Deve listar do banco quando o Redis está fora do ar")
  void listarEventos_shouldReadFromDatabase_whenRedisIsDown() {
    // Act & Assert
    assertThat(eventoService.listarEventos().stream().map(evento -> evento.id()).toList())
        .contains(eventoId);
  }

  @Test
  @DisplayName("Deve remover sem erro quando o Redis está fora do ar")
  void removerEvento_shouldDelete_whenRedisIsDown() {
    // Act
    eventoService.removerEvento(eventoId);

    // Assert
    assertThat(eventoRepository.existsById(eventoId)).isFalse();
  }
}
