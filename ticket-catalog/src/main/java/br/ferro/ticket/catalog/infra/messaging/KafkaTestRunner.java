package br.ferro.ticket.catalog.infra.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaTestRunner implements CommandLineRunner {

  @Override
  public void run(String... args) throws InterruptedException {}
}
