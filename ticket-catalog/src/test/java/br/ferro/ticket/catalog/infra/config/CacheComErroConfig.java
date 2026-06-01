package br.ferro.ticket.catalog.infra.config;

import java.time.Duration;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;

// ⚠️ Com erro de propósito, e só nos testes: sem transactionAware(), o cache é gravado e apagado
// na hora, mesmo que o banco ainda não tenha confirmado. Usado pelo EventoServiceComErro.
@Configuration
public class CacheComErroConfig {

  public static final String CACHE_MANAGER_COM_ERRO = "cacheManagerComErro";
  public static final String CACHE_EVENTO_COM_ERRO = "evento-com-erro";
  public static final String CACHE_EVENTOS_COM_ERRO = "eventos-com-erro";

  @Bean(CACHE_MANAGER_COM_ERRO)
  public RedisCacheManager cacheManagerComErro(
      RedisConnectionFactory connectionFactory, CacheConfig cacheConfig) {
    return RedisCacheManager.builder(connectionFactory)
        .cacheDefaults(cacheConfig.defaultConfig().entryTtl(Duration.ofMinutes(10)))
        .withInitialCacheConfigurations(
            Map.of(
                CACHE_EVENTOS_COM_ERRO,
                cacheConfig.defaultConfig().entryTtl(Duration.ofMinutes(5))))
        .build();
  }
}
