package br.ferro.ticket.catalog.infra.config;

import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.SimpleCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

@Slf4j
@Configuration
@EnableCaching
public class CacheConfig implements CachingConfigurer {

  /**
   * Cria o serializador que converte o valor guardado no Redis de e para JSON.
   *
   * <p>O valor é lido de volta como {@code Object}, então o JSON precisa carregar o tipo
   * concreto. O {@code enableDefaultTyping} grava esse tipo como propriedade ({@code @class}), e
   * não como array invólucro: os DTOs são {@code record} (final), e o array invólucro não é
   * escrito para tipo final, o que fazia toda leitura de cache hit falhar com {@code
   * SerializationException}.
   *
   * <p>Só os pacotes liberados no validador podem ser lidos de volta, o que impede que um JSON
   * adulterado no Redis instancie uma classe qualquer.
   *
   * @return serializador JSON com o tipo concreto gravado em {@code @class}
   */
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

  /**
   * Monta a configuração-base de todo cache: chave em texto simples, valor em JSON com tipo e
   * sem guardar {@code null}. Cada cache só acrescenta o seu TTL a ela.
   *
   * <p>Não guardar {@code null} evita que um recurso criado depois de uma busca vazia continue
   * "não existindo" até o TTL expirar.
   *
   * @return configuração-base, a ser complementada com o TTL de cada cache
   */
  RedisCacheConfiguration defaultConfig() {
    return RedisCacheConfiguration.defaultCacheConfig()
        // Como a CHAVE vira bytes no Redis (texto simples, ex: "evento::5:v0").
        .serializeKeysWith(
            RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
        // Como o VALOR vira bytes (JSON com metadado de tipo, via redisSerializer() acima).
        .serializeValuesWith(
            RedisSerializationContext.SerializationPair.fromSerializer(redisSerializer()))
        // Não guarda "não encontrado" no cache — senão um recurso criado depois de uma busca
        // vazia continuaria "não existindo" até o TTL expirar.
        .disableCachingNullValues();
  }

  /**
   * Define o gerenciador dos caches no Redis, com um TTL por cache: {@code eventos} (a lista)
   * expira em 5 minutos e {@code evento} (um só) em 10. Qualquer outro cache usa 10 minutos.
   *
   * <p>É {@code transactionAware}: dentro de uma transação, o {@code SET} só acontece após o
   * commit e é descartado no rollback, evitando guardar um dado que o banco desfez.
   *
   * @param connectionFactory conexão com o Redis
   * @return gerenciador de cache usado pelo {@code @Cacheable} e pelo {@code @CacheEvict}
   */
  @Bean
  @Primary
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
                defaultConfig().entryTtl(Duration.ofMinutes(10))))
        // Com uma transação aberta, o SET espera o commit; no rollback é descartado.
        .transactionAware()
        // Não configurado aqui, mas vale a pena avaliar:
        // .enableStatistics() = liga métricas de hit/miss por cache, exportáveis ao Micrometer.
        .build();
  }

  /**
   * Define o que fazer quando o Redis falha numa leitura ou gravação de cache.
   *
   * <p>O banco é a fonte da verdade: nos caches {@code evento} e {@code eventos}, com o Redis
   * fora, a falha é apenas registrada em log e a leitura segue para o banco. Nos demais vale o
   * comportamento padrão, que propaga a exceção.
   *
   * @return tratador de erros aplicado a todas as operações de cache
   */
  @Override
  public CacheErrorHandler errorHandler() {
    return new SimpleCacheErrorHandler() {
      /**
       * Falha no {@code GET}: se o cache tolera, o Spring trata como miss e executa o método,
       * indo ao banco.
       */
      @Override
      public void handleCacheGetError(RuntimeException e, Cache cache, Object key) {
        if (!toleraFalha(cache)) {
          super.handleCacheGetError(e, cache, key);
        }
        log.warn("Redis indisponível ao ler {}: seguindo para o banco", key, e);
      }

      /** Falha no {@code SET}: se o cache tolera, a resposta sai normalmente, só sem cópia. */
      @Override
      public void handleCachePutError(
          RuntimeException e, Cache cache, Object key, Object value) {
        if (!toleraFalha(cache)) {
          super.handleCachePutError(e, cache, key, value);
        }
        log.warn("Redis indisponível ao gravar {}: resposta segue sem cache", key, e);
      }
    };
  }

  /**
   * Diz se o cache pode ficar sem o Redis sem derrubar a requisição.
   *
   * @param cache cache em que a operação falhou
   * @return {@code true} para {@code evento} e {@code eventos}; {@code false} para os demais
   */
  private static boolean toleraFalha(Cache cache) {
    return CacheConstants.CACHE_EVENTO.equals(cache.getName())
        || CacheConstants.CACHE_EVENTOS.equals(cache.getName());
  }
}
