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
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

@Configuration
@EnableCaching
public class CacheConfig {

  // O valor é lido de volta como Object, então o JSON precisa carregar o tipo concreto.
  // enableDefaultTyping grava esse tipo como PROPRIEDADE (@class) — e não como array
  // invólucro: os DTOs são record (final), e o array invólucro não é escrito para tipo
  // final, o que fazia toda leitura de cache hit falhar com SerializationException.
  private GenericJacksonJsonRedisSerializer redisSerializer() {
    // allowIfSubType, e não allowIfBaseType: o valor é lido como Object, então o tipo BASE
    // é sempre java.lang.Object. Quem precisa ser autorizado é o tipo CONCRETO lido do JSON.
    BasicPolymorphicTypeValidator validadorDeTipos =
        BasicPolymorphicTypeValidator.builder()
            .allowIfSubType("br.ferro.ticket")
            .allowIfSubType("java.util")
            .allowIfSubType("java.math")
            .allowIfSubType("java.time")
            .build();

    return GenericJacksonJsonRedisSerializer.builder()
        .enableDefaultTyping(validadorDeTipos)
        // Grava declarando a raiz como Object. Sem isso, o Jackson escreve o tipo das
        // propriedades mas não o da raiz, e um método que devolve List (listarEventos)
        // guarda um array puro que ninguém consegue ler de volta.
        .writer((mapper, valor) -> mapper.writerFor(Object.class).writeValueAsBytes(valor))
        .build();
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
        // .transactionAware() = se houver uma transação aberta, gravar e apagar no cache fica
        //   AGENDADO para depois do commit. Se der rollback, o cache não é mexido.
        //   Sem ele, o cache é mexido na hora, mesmo que o banco ainda não tenha confirmado.
        //   Não resolve a corrida do CacheConcorrenciaTest (leitor atrasado grava dado velho).
        // .enableStatistics() = liga métricas de hit/miss por cache, exportáveis ao Micrometer.
        .build();
  }
}
