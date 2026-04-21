package br.ferro.ticket.catalog.infra.messaging;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class EventoConsumer {
  @PostConstruct
  public void init() {
    log.info("🎧 CONSUMER INICIALIZADO E ESCUTANDO O TÓPICO: tickethigh.catalog.evento.criado");
  }

  @KafkaListener(topics = "tickethigh.catalog.evento.criado", groupId = "ticket-catalog-group")
  public void consumir(String mensagem) {
    log.info("🔥 FINALMENTE RECEBI: {}", mensagem);
  }
}
