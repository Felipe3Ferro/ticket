package br.ferro.ticket.orders.app.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.ferro.ticket.orders.domain.repository.MensagemProcessadaRepository;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EventoServiceTest {

  private static final String PAYLOAD = "{\"nome\":\"Show de Rock\"}";

  @Mock private MensagemProcessadaRepository mensagemProcessadaRepository;
  @InjectMocks private EventoService eventoService;

  @Test
  @DisplayName("Deve registrar o ID e processar quando a mensagem é nova")
  void processarEventoCriado_shouldRegisterAndProcess_whenMessageIsNew() {
    // Arrange
    UUID idMensagem = UUID.randomUUID();
    when(mensagemProcessadaRepository.registrarSeNova(idMensagem)).thenReturn(1);

    // Act
    eventoService.processarEventoCriado(idMensagem, PAYLOAD);

    // Assert
    verify(mensagemProcessadaRepository).registrarSeNova(idMensagem);
  }

  @Test
  @DisplayName("Deve descartar sem erro quando a mensagem já foi processada")
  void processarEventoCriado_shouldDiscardWithoutError_whenMessageIsDuplicate() {
    // Arrange
    UUID idMensagem = UUID.randomUUID();
    when(mensagemProcessadaRepository.registrarSeNova(idMensagem)).thenReturn(0);

    // Act & Assert — retornar normalmente faz o Kafka avançar o marcador da duplicata
    assertThatCode(() -> eventoService.processarEventoCriado(idMensagem, PAYLOAD))
        .doesNotThrowAnyException();
    verify(mensagemProcessadaRepository).registrarSeNova(idMensagem);
  }
}
