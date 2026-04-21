package br.ferro.ticket.catalog.infra.messaging;

import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EventoProducer {

  private final KafkaTemplate<String, String> kafkaTemplate;

  public void enviar(String topico, String mensagem) {
    try {
      log.info("Tentando enviar...");
      kafkaTemplate.send(topico, mensagem).get(10, TimeUnit.SECONDS); // Espera até 10s
      log.info("Confirmado pelo Broker!");
    } catch (Exception e) {
      log.error("ERRO CRÍTICO: O Kafka não recebeu a mensagem!", e);
    }
  }
}
