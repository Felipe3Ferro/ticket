package br.ferro.ticket.catalog;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import({PostgresDescartavel.class, RedisDescartavel.class})
class TicketApplicationTests {

  @Autowired private DataSource dataSource;

  @Test
  @DisplayName(
      "Deve carregar o contexto da aplicação quando todas as dependências estão configuradas")
  void contextLoads_shouldLoad_whenAllDependenciesConfigured() {}

  @Test
  @DisplayName("Deve retornar conexão válida quando o DataSource está configurado")
  void testDatabaseConnection_shouldReturnValidConnection_whenDataSourceIsConfigured()
      throws SQLException {
    // Arrange — dataSource injetado via @SpringBootTest

    // Act
    assertNotNull(dataSource, "O DataSource não foi inicializado corretamente pelo Spring.");
    try (Connection connection = dataSource.getConnection()) {
      // Assert
      assertTrue(connection.isValid(2), "Não foi possível validar a conexão com o banco de dados.");
    }
  }
}
