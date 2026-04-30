package br.ferro.ticket.catalog.infra.messaging;

import br.ferro.ticket.catalog.infra.config.MensagemHeaders;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EventoProducer {

  private final KafkaTemplate<String, String> kafkaTemplateTexto;

  public CompletableFuture<SendResult<String, String>> enviar(
      String topico, UUID idMensagem, String mensagem) {
    log.info("Tentando enviar...");
    ProducerRecord<String, String> registro = new ProducerRecord<>(topico, mensagem);
    registro
        .headers()
        .add(MensagemHeaders.ID_MENSAGEM, idMensagem.toString().getBytes(StandardCharsets.UTF_8));

    return kafkaTemplateTexto
        .send(registro)
        .whenComplete(
            (result, ex) -> {
              if (ex != null) {
                log.error("ERRO CRÍTICO: O Kafka não recebeu a mensagem!", ex);
              } else {
                log.info("Confirmado pelo Broker!");
              }
            });
  }
}
