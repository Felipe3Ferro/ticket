package br.ferro.ticket.orders;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

// Listener desligado: o teste só valida o contexto e não deve consumir mensagens reais do tópico.
@SpringBootTest(properties = "spring.kafka.listener.auto-startup=false")
@Import(PostgresDescartavel.class)
class TicketOrdersApplicationTests {

  @Test
  @DisplayName("Deve subir o contexto e aplicar as migrations quando o ordersdb está no ar")
  void contextLoads_shouldStart_whenInfraIsUp() {
    // Sobe o Spring inteiro: Flyway aplica as migrations e o Hibernate valida o esquema.
  }
}
