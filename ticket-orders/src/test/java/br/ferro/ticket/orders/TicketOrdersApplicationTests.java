package br.ferro.ticket.orders;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class TicketOrdersApplicationTests {

  @Test
  @DisplayName("Deve subir o contexto e aplicar as migrations quando o ordersdb está no ar")
  void contextLoads_shouldStart_whenInfraIsUp() {
    // Sobe o Spring inteiro: Flyway aplica as migrations e o Hibernate valida o esquema.
  }
}
