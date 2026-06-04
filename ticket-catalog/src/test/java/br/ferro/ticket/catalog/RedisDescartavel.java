package br.ferro.ticket.catalog;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/** Sobe um Redis no Docker só para o teste e o joga fora no fim. */
@TestConfiguration(proxyBeanMethods = false)
public class RedisDescartavel {

  private static final int PORTA_REDIS = 6379;

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>("redis:8-alpine").withExposedPorts(PORTA_REDIS);
  }
}
