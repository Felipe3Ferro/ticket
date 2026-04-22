package br.ferro.ticket.catalog.infra.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EventoProducer {

  private final KafkaTemplate<String, Object> kafkaTemplate;

  public void enviar(String topico, Object mensagem) {
    log.info("Tentando enviar...");
    kafkaTemplate
        .send(topico, mensagem)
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
