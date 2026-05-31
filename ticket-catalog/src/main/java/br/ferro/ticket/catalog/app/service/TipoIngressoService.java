package br.ferro.ticket.catalog.app.service;

import br.ferro.ticket.catalog.app.dto.TipoIngressoEventoDTO;
import br.ferro.ticket.catalog.app.dto.TipoIngressoRequestDTO;
import br.ferro.ticket.catalog.app.dto.TipoIngressoResponseDTO;
import br.ferro.ticket.catalog.app.exception.ResourceNotFoundException;
import br.ferro.ticket.catalog.app.mapper.TipoIngressoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.domain.repository.TipoIngressoRepository;
import br.ferro.ticket.catalog.infra.config.KafkaTopics;
import br.ferro.ticket.catalog.infra.config.VersaoCache;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TipoIngressoService {

  private final TipoIngressoRepository tipoIngressoRepository;
  private final EventoRepository eventoRepository;
  private final TipoIngressoMapper tipoIngressoMapper;
  private final OutboxPublisher outboxPublisher;
  private final VersaoCache versaoCache;

  @Transactional
  public TipoIngressoResponseDTO adicionar(UUID eventoId, TipoIngressoRequestDTO requestDTO) {
    Evento evento =
        eventoRepository
            .findById(eventoId)
            .orElseThrow(
                () -> new ResourceNotFoundException("Evento não encontrado com o ID: " + eventoId));

    TipoIngresso tipoIngresso = tipoIngressoMapper.toEntity(requestDTO);
    tipoIngresso.setEvento(evento);

    TipoIngresso salvo = tipoIngressoRepository.save(tipoIngresso);
    TipoIngressoResponseDTO responseDTO = tipoIngressoMapper.toResponseDTO(salvo);

    outboxPublisher.registrar(
        KafkaTopics.TIPO_INGRESSO_CRIADO, new TipoIngressoEventoDTO(eventoId, responseDTO));
    // O evento em cache carrega os tipos de ingresso.
    versaoCache.invalidarEventoELista(eventoId);

    return responseDTO;
  }

  // Sem cache de propósito: o conteúdo principal é preço e estoque, que mudam a cada venda.
  @Transactional(readOnly = true)
  public List<TipoIngressoResponseDTO> listarPorEvento(UUID eventoId) {
    if (!eventoRepository.existsById(eventoId)) {
      throw new ResourceNotFoundException("Evento não encontrado com o ID: " + eventoId);
    }
    return tipoIngressoRepository.findAllByEventoId(eventoId).stream()
        .map(tipoIngressoMapper::toResponseDTO)
        .toList();
  }

  @Transactional(readOnly = true)
  public TipoIngressoResponseDTO buscarPorId(UUID eventoId, UUID id) {
    return tipoIngressoRepository
        .findByIdAndEventoId(id, eventoId)
        .map(tipoIngressoMapper::toResponseDTO)
        .orElseThrow(
            () -> new ResourceNotFoundException("Tipo de ingresso não encontrado com o ID: " + id));
  }

  @Transactional
  public void remover(UUID eventoId, UUID id) {
    TipoIngresso existente =
        tipoIngressoRepository
            .findByIdAndEventoId(id, eventoId)
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Tipo de ingresso não encontrado com o ID: " + id));

    TipoIngressoResponseDTO responseDTO = tipoIngressoMapper.toResponseDTO(existente);
    tipoIngressoRepository.delete(existente);

    outboxPublisher.registrar(
        KafkaTopics.TIPO_INGRESSO_REMOVIDO, new TipoIngressoEventoDTO(eventoId, responseDTO));
    versaoCache.invalidarEventoELista(eventoId);
  }
}
