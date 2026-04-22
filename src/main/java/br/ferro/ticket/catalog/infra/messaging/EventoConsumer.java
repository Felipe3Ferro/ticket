package br.ferro.ticket.catalog.infra.messaging;

import br.ferro.ticket.catalog.infra.config.KafkaTopics;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class EventoConsumer {
  @PostConstruct
  public void init() {
    log.info("🎧 CONSUMER INICIALIZADO E ESCUTANDO O TÓPICO: {}", KafkaTopics.EVENTO_CRIADO);
  }

  @KafkaListener(topics = KafkaTopics.EVENTO_CRIADO, groupId = "ticket-catalog-group")
  public void consumir(Object mensagem) {
    log.info("🔥 FINALMENTE RECEBI (texto): {}", mensagem);
  }
}
