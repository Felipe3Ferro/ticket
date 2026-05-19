package br.ferro.ticket.orders.infra.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

// Substitui o tratador padrão (10 tentativas sem espera e depois descarta a mensagem).
// O Spring Boot aplica este bean a todos os @KafkaListener automaticamente.
@Configuration
public class KafkaErrorHandlerConfig {

  private static final long INTERVALO_INICIAL_MS = 1000;
  private static final double MULTIPLICADOR = 2.0;
  private static final int RETENTATIVAS = 4; // 1s, 2s, 4s, 8s

  // Partição negativa: o Kafka escolhe a partição da DLT. Repetir a partição original
  // falharia se a DLT tivesse menos partições que o tópico original.
  private static final int PARTICAO_ESCOLHIDA_PELO_KAFKA = -1;

  @Bean
  public DefaultErrorHandler errorHandler(KafkaTemplate<?, ?> kafkaTemplate) {
    var recoverer =
        new DeadLetterPublishingRecoverer(
            kafkaTemplate,
            (mensagem, erro) ->
                new TopicPartition(KafkaTopics.EVENTO_CRIADO_DLT, PARTICAO_ESCOLHIDA_PELO_KAFKA));

    var backOff = new ExponentialBackOff(INTERVALO_INICIAL_MS, MULTIPLICADOR);
    backOff.setMaxAttempts(RETENTATIVAS);

    return new DefaultErrorHandler(recoverer, backOff);
  }
}
