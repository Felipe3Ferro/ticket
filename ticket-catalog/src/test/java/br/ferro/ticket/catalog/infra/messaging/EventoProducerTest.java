package br.ferro.ticket.catalog.infra.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.ferro.ticket.catalog.infra.config.MensagemHeaders;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@ExtendWith(MockitoExtension.class)
class EventoProducerTest {

  private static final String TOPICO = "tickethigh.catalog.evento.criado";
  private static final String MENSAGEM = "{\"nome\":\"Show de Rock\"}";

  @Mock private KafkaTemplate<String, String> kafkaTemplate;
  @Captor private ArgumentCaptor<ProducerRecord<String, String>> registroCaptor;
  @InjectMocks private EventoProducer eventoProducer;

  @Test
  @DisplayName("Deve enviar tópico, payload e ID no header quando enviar é chamado")
  void enviar_shouldSendTopicPayloadAndIdHeader_whenCalled() {
    // Arrange
    UUID idMensagem = UUID.randomUUID();
    when(kafkaTemplate.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .thenReturn(CompletableFuture.completedFuture(null));

    // Act
    eventoProducer.enviar(TOPICO, idMensagem, MENSAGEM);

    // Assert
    verify(kafkaTemplate).send(registroCaptor.capture());
    ProducerRecord<String, String> registro = registroCaptor.getValue();
    assertThat(registro.topic()).isEqualTo(TOPICO);
    assertThat(registro.value()).isEqualTo(MENSAGEM);
    assertThat(registro.headers().lastHeader(MensagemHeaders.ID_MENSAGEM).value())
        .isEqualTo(idMensagem.toString().getBytes(StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("Deve devolver futuro com falha quando o Kafka falha no envio")
  void enviar_shouldReturnFailedFuture_whenKafkaSendFails() {
    // Arrange
    var futuroComFalha = new CompletableFuture<SendResult<String, String>>();
    futuroComFalha.completeExceptionally(new RuntimeException("Kafka indisponível"));
    when(kafkaTemplate.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .thenReturn(futuroComFalha);

    // Act
    var resultado = eventoProducer.enviar(TOPICO, UUID.randomUUID(), MENSAGEM);

    // Assert — o relay depende dessa falha para não marcar o bilhete como enviado
    assertThat(resultado).isCompletedExceptionally();
  }
}
