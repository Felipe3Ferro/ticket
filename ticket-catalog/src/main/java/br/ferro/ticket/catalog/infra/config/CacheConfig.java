package br.ferro.ticket.catalog.infra.config;

import java.time.Duration;
import java.util.Map;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

@Configuration
@EnableCaching
public class CacheConfig {

  private GenericJacksonJsonRedisSerializer redisSerializer() {
    ObjectMapper mapper =
        JsonMapper.builder()
            .activateDefaultTyping(
                BasicPolymorphicTypeValidator.builder()
                    .allowIfBaseType("br.ferro.ticket")
                    .allowIfBaseType("java.util")
                    .build(),
                DefaultTyping.NON_FINAL)
            .build();
    return new GenericJacksonJsonRedisSerializer(mapper);
  }

  private RedisCacheConfiguration defaultConfig() {
    return RedisCacheConfiguration.defaultCacheConfig()
        // Como a CHAVE vira bytes no Redis (texto simples, ex: "evento::5").
        .serializeKeysWith(
            RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
        // Como o VALOR vira bytes (JSON com metadado de tipo, via redisSerializer() acima).
        .serializeValuesWith(
            RedisSerializationContext.SerializationPair.fromSerializer(redisSerializer()))
        // Não guarda "não encontrado" no cache — senão um recurso criado depois de uma busca
        // vazia continuaria "não existindo" até o TTL expirar.
        .disableCachingNullValues();
  }

  @Bean
  public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory) {
    return RedisCacheManager.builder(connectionFactory)
        // TTL padrão para qualquer cache não listado abaixo.
        .cacheDefaults(defaultConfig().entryTtl(Duration.ofMinutes(10)))
        // TTL por nome de cache — decisão de negócio: dado que muda mais tem TTL mais curto.
        .withInitialCacheConfigurations(
            Map.of(
                CacheConstants.CACHE_EVENTOS,
                defaultConfig().entryTtl(Duration.ofMinutes(5)),
                CacheConstants.CACHE_EVENTO,
                defaultConfig().entryTtl(Duration.ofMinutes(10)),
                CacheConstants.CACHE_TIPOS_INGRESSO,
                defaultConfig().entryTtl(Duration.ofMinutes(5))))
        // Não configurado aqui, mas existe e vale a pena avaliar:
        // .transactionAware() = só efetiva escrita/remoção no cache após a @Transactional
        //   do método comitar — evita cachear algo que é revertido num rollback.
        // .enableStatistics() = liga métricas de hit/miss por cache, exportáveis ao Micrometer.
        .build();
  }
}
