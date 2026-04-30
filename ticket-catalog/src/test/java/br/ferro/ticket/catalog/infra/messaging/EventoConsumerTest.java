package br.ferro.ticket.catalog.infra.messaging;

import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class EventoConsumerTest {

  private final EventoConsumer eventoConsumer = new EventoConsumer();

  @Test
  @DisplayName("Deve processar mensagem sem lançar exceção quando mensagem válida é recebida")
  void consumir_shouldProcessWithoutException_whenValidMessageReceived() {
    // Arrange
    var mensagem = "{\"nome\":\"Show de Rock\"}";

    // Act & Assert
    assertThatCode(() -> eventoConsumer.consumir(mensagem)).doesNotThrowAnyException();
  }
}
