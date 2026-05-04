package br.ferro.ticket.catalog.infra.config;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

@Configuration
public class KafkaConfig {

  @Value("${spring.kafka.bootstrap-servers}")
  private String bootstrapServers;

  // O catálogo só publica, e o que publica é o payload da outbox, que já é texto JSON
  // (serializado pelo OutboxPublisher). Por isso o valor usa StringSerializer: o JSON segue
  // exatamente como está no banco. Um JacksonJsonSerializer o serializaria uma segunda vez,
  // embrulhando o JSON em aspas.
  @Bean
  public ProducerFactory<String, String> producerFactory() {
    Map<String, Object> props = new HashMap<>();
    // Endereço(s) inicial(is) do cluster Kafka — o cliente descobre o resto sozinho depois.
    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    // Não configurados aqui, mas existem e valem a pena para produção:
    // ACKS_CONFIG ("all") = espera todas as réplicas confirmarem antes de considerar sucesso.
    // ENABLE_IDEMPOTENCE_CONFIG (true) = evita duplicar mensagem em caso de reenvio por timeout.
    return new DefaultKafkaProducerFactory<>(props);
  }

  @Bean
  public KafkaTemplate<String, String> kafkaTemplate() {
    return new KafkaTemplate<>(producerFactory());
  }
}
