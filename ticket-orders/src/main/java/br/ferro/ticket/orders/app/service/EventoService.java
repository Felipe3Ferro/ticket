package br.ferro.ticket.orders.app.service;

import br.ferro.ticket.orders.domain.repository.MensagemProcessadaRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class EventoService {

  // ⚠️ Chave de estudo: com true, o processamento falha de propósito.
  private static final boolean SIMULAR_FALHA = false;

  private final MensagemProcessadaRepository mensagemProcessadaRepository;

  // Registro do ID e processamento na mesma transação: se o processamento falhar, o
  // rollback desfaz o registro e a próxima entrega da mensagem é processada de verdade.
  @Transactional
  public void processarEventoCriado(UUID idMensagem, String payload) {
    if (mensagemProcessadaRepository.registrarSeNova(idMensagem) == 0) {
      log.warn("Mensagem {} já foi processada: descartando como duplicata", idMensagem);
      return;
    }

    if (SIMULAR_FALHA) {
      throw new IllegalStateException("Falha simulada ao processar a mensagem " + idMensagem);
    }
    log.info("Mensagem {} processada: {}", idMensagem, payload);
  }
}
