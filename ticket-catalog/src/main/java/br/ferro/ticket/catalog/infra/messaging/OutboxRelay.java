package br.ferro.ticket.catalog.infra.messaging;

import br.ferro.ticket.catalog.domain.entity.OutboxEvento;
import br.ferro.ticket.catalog.domain.repository.OutboxEventoRepository;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

  private static final long TIMEOUT_CONFIRMACAO_SEGUNDOS = 10;
  private static final int TAMANHO_LOTE = 100;
  private static final long INTERVALO_MS = 1000;

  private final OutboxEventoRepository outboxEventoRepository;
  private final EventoProducer eventoProducer;

  // ⚠️ TEMPORÁRIO, só para estudo: rodando à meia-noite para o relay não poluir o log com a
  // consulta de bilhetes pendentes a cada segundo. Enquanto estiver assim, NADA é publicado
  // no Kafka. Reverter para:
  @Scheduled(fixedDelay = INTERVALO_MS)
  // @Scheduled(cron = "0 0 0 * * *")
  public void publicarPendentes() {
    List<OutboxEvento> pendentes =
        outboxEventoRepository.findByEnviadoEmIsNullOrderByCriadoEmAsc(
            PageRequest.ofSize(TAMANHO_LOTE));
    if (pendentes.isEmpty()) {
      return;
    }

    int publicados = 0;
    for (OutboxEvento bilhete : pendentes) {
      if (!tentarPublicar(bilhete)) {
        break;
      }
      publicados++;
    }
    log.info("Relay publicou {} de {} bilhetes pendentes", publicados, pendentes.size());
  }

  private boolean tentarPublicar(OutboxEvento bilhete) {
    try {
      eventoProducer
          .enviar(bilhete.getTopico(), bilhete.getId(), bilhete.getPayload())
          .get(TIMEOUT_CONFIRMACAO_SEGUNDOS, TimeUnit.SECONDS);

      bilhete.marcarComoEnviado();
      outboxEventoRepository.save(bilhete);
      log.debug("Bilhete {} publicado e marcado como enviado", bilhete.getId());
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      log.warn("Relay interrompido ao publicar o bilhete {}", bilhete.getId());
      return false;
    } catch (Exception e) {
      log.warn("Falha ao publicar o bilhete {}; será tentado no próximo ciclo", bilhete.getId(), e);
      return false;
    }
  }
}
