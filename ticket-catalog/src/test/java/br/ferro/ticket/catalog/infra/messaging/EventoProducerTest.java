package br.ferro.ticket.catalog.infra.messaging;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@ExtendWith(MockitoExtension.class)
class EventoProducerTest {

  @Mock private KafkaTemplate<String, String> kafkaTemplate;
  @InjectMocks private EventoProducer eventoProducer;

  @Test
  @DisplayName("Deve chamar send() com tópico e mensagem corretos quando enviar é chamado")
  void enviar_shouldCallSendWithCorrectArgs_whenCalled() {
    // Arrange
    var topico = "tickethigh.catalog.evento.criado";
    var mensagem = "{\"nome\":\"Show de Rock\"}";
    when(kafkaTemplate.send(anyString(), anyString()))
        .thenReturn(CompletableFuture.completedFuture(null));

    // Act
    eventoProducer.enviar(topico, mensagem);

    // Assert
    verify(kafkaTemplate).send(topico, mensagem);
  }

  @Test
  @DisplayName("Deve completar sem propagar exceção quando kafka falha no envio")
  void enviar_shouldNotPropagateException_whenKafkaSendFails() {
    // Arrange
    var topico = "tickethigh.catalog.evento.criado";
    var mensagem = "{\"nome\":\"Show de Rock\"}";
    var failedFuture = new CompletableFuture<SendResult<String, String>>();
    failedFuture.completeExceptionally(new RuntimeException("Kafka indisponível"));
    when(kafkaTemplate.send(anyString(), anyString())).thenReturn(failedFuture);

    // Act & Assert — erro capturado no whenComplete e logado, nunca relançado
    assertThatCode(() -> eventoProducer.enviar(topico, mensagem)).doesNotThrowAnyException();
    verify(kafkaTemplate).send(topico, mensagem);
  }
}
