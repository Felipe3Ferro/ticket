package br.ferro.ticket.catalog.infra.config;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

@Configuration
@EnableKafka
public class KafkaConfig {

  @Value("${spring.kafka.bootstrap-servers}")
  private String bootstrapServers;

  // ===== PRODUCER =====
  @Bean
  public ProducerFactory<String, Object> producerFactory() {
    Map<String, Object> props = new HashMap<>();
    // Endereço(s) inicial(is) do cluster Kafka — o cliente descobre o resto sozinho
    // depois.
    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    // Chave continua String; o VALOR agora é serializado como JSON automaticamente,
    // a partir
    // de qualquer objeto (DTO), via JacksonJsonSerializer — sucessor do
    // JsonSerializer,
    // deprecated desde o Kafka 4.0 (CLAUDE.md, seção 4.4).
    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    // Não configurados aqui, mas existem e valem a pena para produção:
    // ACKS_CONFIG ("all") = espera todas as réplicas confirmarem antes de
    // considerar sucesso.
    // ENABLE_IDEMPOTENCE_CONFIG (true) = evita duplicar mensagem em caso de reenvio
    // por timeout.
    return new DefaultKafkaProducerFactory<>(props);
  }

  @Bean
  public KafkaTemplate<String, Object> kafkaTemplate() {
    return new KafkaTemplate<>(producerFactory());
  }

  // Segundo producer, para texto que já é JSON (o payload da outbox). Com
  // StringSerializer o
  // valor segue exatamente como está guardado no banco; o JacksonJsonSerializer
  // acima o
  // serializaria uma segunda vez, embrulhando o JSON em aspas.
  @Bean
  public ProducerFactory<String, String> producerFactoryTexto() {
    Map<String, Object> props = new HashMap<>();
    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    return new DefaultKafkaProducerFactory<>(props);
  }

  @Bean
  public KafkaTemplate<String, String> kafkaTemplateTexto() {
    return new KafkaTemplate<>(producerFactoryTexto());
  }

  // ===== CONSUMER =====
  @Bean
  public ConsumerFactory<String, String> consumerFactory() {
    Map<String, Object> props = new HashMap<>();
    props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    // Identifica o grupo de consumers — Kafka garante que cada mensagem é lida uma
    // vez por grupo;
    // grupos diferentes recebem cópias independentes das mesmas mensagens.
    props.put(ConsumerConfig.GROUP_ID_CONFIG, "ticket-catalog-group");
    // Se este grupo nunca leu o tópico: "earliest" = lê o log inteiro desde o
    // começo;
    // "latest" ignoraria tudo que já foi publicado e só pegaria mensagens novas.
    props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    // Não configurados aqui, mas existem e valem a pena para produção:
    // MAX_POLL_RECORDS_CONFIG = quantas mensagens buscar por vez numa chamada de
    // poll.
    // ENABLE_AUTO_COMMIT_CONFIG (false) = confirmar o offset manualmente só após
    // processar com
    // sucesso.
    return new DefaultKafkaConsumerFactory<>(props);
  }

  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory() {
    ConcurrentKafkaListenerContainerFactory<String, String> factory = new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory());
    // Não configurados aqui, mas existem e valem a pena para produção:
    // factory.setConcurrency(n) = n threads consumindo em paralelo o mesmo tópico.
    // factory.setCommonErrorHandler(new DefaultErrorHandler(new
    // DeadLetterPublishingRecoverer(...)))
    // = manda mensagem que falhou no @KafkaListener pra um tópico de dead-letter em
    // vez de
    // perder.
    return factory;
  }
}
