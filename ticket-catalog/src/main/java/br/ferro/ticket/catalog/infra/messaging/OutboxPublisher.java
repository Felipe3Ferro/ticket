package br.ferro.ticket.catalog.infra.messaging;

import br.ferro.ticket.catalog.domain.entity.OutboxEvento;
import br.ferro.ticket.catalog.domain.repository.OutboxEventoRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxPublisher {

  private final OutboxEventoRepository outboxEventoRepository;
  private final ObjectMapper objectMapper;

  @Transactional(propagation = Propagation.MANDATORY)
  public void registrar(String topico, Object mensagem) {
    OutboxEvento bilhete =
        OutboxEvento.builder()
            .topico(topico)
            .payload(objectMapper.writeValueAsString(mensagem))
            .build();

    OutboxEvento bilheteSalvo = outboxEventoRepository.save(bilhete);
    log.debug("Bilhete {} registrado na outbox para o tópico {}", bilheteSalvo.getId(), topico);
  }
}
