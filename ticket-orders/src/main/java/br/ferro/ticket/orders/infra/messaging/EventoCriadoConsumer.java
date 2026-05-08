package br.ferro.ticket.orders.infra.messaging;

import br.ferro.ticket.orders.app.service.EventoService;
import br.ferro.ticket.orders.infra.config.KafkaTopics;
import br.ferro.ticket.orders.infra.config.MensagemHeaders;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

// Só traduz a mensagem do Kafka (header + payload) e delega ao service.
@Slf4j
@Component
@RequiredArgsConstructor
public class EventoCriadoConsumer {

  private final EventoService eventoService;

  @KafkaListener(topics = KafkaTopics.EVENTO_CRIADO)
  public void consumir(ConsumerRecord<String, String> mensagem) {
    UUID idMensagem = lerIdMensagem(mensagem);
    log.info("Recebi a mensagem {}", idMensagem);
    eventoService.processarEventoCriado(idMensagem, mensagem.value());
  }

  private UUID lerIdMensagem(ConsumerRecord<String, String> mensagem) {
    byte[] valor = mensagem.headers().lastHeader(MensagemHeaders.ID_MENSAGEM).value();
    return UUID.fromString(new String(valor, StandardCharsets.UTF_8));
  }
}
