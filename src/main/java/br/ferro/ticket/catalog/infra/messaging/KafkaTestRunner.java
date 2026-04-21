package br.ferro.ticket.catalog.infra.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaTestRunner implements CommandLineRunner {

  private final EventoProducer eventoProducer;

  @Override
  public void run(String... args) throws InterruptedException {
    // Espera o consumer registrar no Kafka (mais tempo!)
    Thread.sleep(5000);

    log.info("Publicando mensagem de teste no Kafka...");
    eventoProducer.enviar("tickethigh.catalog.evento.criado", "Evento de teste - startup");

    // Espera o consumer processar a mensagem
    Thread.sleep(2000);
  }
}
