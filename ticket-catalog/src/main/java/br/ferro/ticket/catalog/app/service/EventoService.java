package br.ferro.ticket.catalog.app.service;

import br.ferro.ticket.catalog.app.dto.EventoRequestDTO;
import br.ferro.ticket.catalog.app.dto.EventoResponseDTO;
import br.ferro.ticket.catalog.app.exception.ResourceNotFoundException;
import br.ferro.ticket.catalog.app.mapper.EventoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.config.CacheConstants;
import br.ferro.ticket.catalog.infra.config.KafkaTopics;
import br.ferro.ticket.catalog.infra.config.VersaoCache;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// As chaves do cache levam uma versão (VersaoCache): quem muda o dado troca a versão em vez de
// apagar a cópia.
@Service
@RequiredArgsConstructor
public class EventoService {

  private final EventoRepository eventoRepository;
  private final EventoMapper eventoMapper;
  private final OutboxPublisher outboxPublisher;
  private final VersaoCache versaoCache;

  @Transactional
  public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) {
    Evento evento = eventoMapper.toEntity(eventoRequestDTO);
    evento.definirTiposIngresso(evento.getTiposIngresso());
    Evento eventoSalvo = eventoRepository.save(evento);
    EventoResponseDTO responseDTO = eventoMapper.toResponseDTO(eventoSalvo);

    outboxPublisher.registrar(KafkaTopics.EVENTO_CRIADO, responseDTO);
    versaoCache.invalidarListaDeEventos();

    return responseDTO;
  }

  @Transactional(readOnly = true)
  @Cacheable(value = CacheConstants.CACHE_EVENTOS, key = "@versaoCache.chaveDaListaDeEventos()")
  public List<EventoResponseDTO> listarEventos() {
    return eventoRepository.findAllWithTiposIngresso().stream()
        .map(eventoMapper::toResponseDTO)
        .toList();
  }

  @Transactional(readOnly = true)
  @Cacheable(value = CacheConstants.CACHE_EVENTO, key = "@versaoCache.chaveDoEvento(#id)")
  public EventoResponseDTO buscarEventoPorId(UUID id) {
    return eventoRepository
        .findByIdWithTiposIngresso(id)
        .map(eventoMapper::toResponseDTO)
        .orElseThrow(() -> new ResourceNotFoundException("Evento não encontrado com o ID: " + id));
  }

  @Transactional
  public void removerEvento(UUID id) {
    Evento evento =
        eventoRepository
            .findById(id)
            .orElseThrow(
                () -> new ResourceNotFoundException("Evento não encontrado com o ID: " + id));

    // Mapeado ANTES do delete: a entidade ainda está gerenciada pela sessão, então o
    // tiposIngresso (lazy) carrega normalmente dentro desta transação.
    EventoResponseDTO responseDTO = eventoMapper.toResponseDTO(evento);
    eventoRepository.delete(evento);

    outboxPublisher.registrar(KafkaTopics.EVENTO_REMOVIDO, responseDTO);
    versaoCache.invalidarEventoELista(id);
  }
}
