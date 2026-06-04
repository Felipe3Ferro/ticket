package br.ferro.ticket.catalog;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Sobe um Postgres no Docker só para o teste e o joga fora no fim. O {@code @ServiceConnection}
 * faz o Spring usar a URL, o usuário e a senha desse container no lugar dos do application.yml.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresDescartavel {

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:15-alpine");
  }
}
