package br.ferro.ticket.catalog.infra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

@SpringBootTest(properties = "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}")
@EmbeddedKafka(
    partitions = 1,
    topics = {EventoKafkaIntegrationTest.TOPICO_EVENTO_CRIADO})
class EventoKafkaIntegrationTest {

  static final String TOPICO_EVENTO_CRIADO = "tickethigh.catalog.evento.criado";

  @Autowired private EventoProducer eventoProducer;
  @Autowired private EmbeddedKafkaBroker embeddedKafkaBroker;

  @Test
  @DisplayName("Deve entregar mensagem no broker quando producer envia para o tópico")
  void enviar_shouldDeliverMessageToBroker_whenProducerSendsToTopic() {
    // Arrange
    var mensagem = "{\"nome\":\"Show de Rock\"}";
    Map<String, Object> props = new HashMap<>();
    props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, embeddedKafkaBroker.getBrokersAsString());
    props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-consumer");
    props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "true");
    props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    var consumer =
        new DefaultKafkaConsumerFactory<String, String>(
                props, new StringDeserializer(), new StringDeserializer())
            .createConsumer();
    embeddedKafkaBroker.consumeFromEmbeddedTopics(consumer, TOPICO_EVENTO_CRIADO);

    // Posiciona consumer no fim do tópico para ignorar mensagens de startup
    var endOffsets = consumer.endOffsets(consumer.assignment());
    consumer.assignment().forEach(tp -> consumer.seek(tp, endOffsets.getOrDefault(tp, 0L)));

    // Act
    eventoProducer.enviar(TOPICO_EVENTO_CRIADO, mensagem);

    // Assert
    var records = KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(10));
    assertThat(records).extracting(ConsumerRecord::value).contains(mensagem);
    consumer.close();
  }
}
