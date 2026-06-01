package br.ferro.ticket.catalog.app.service;

import static br.ferro.ticket.catalog.infra.config.CacheComErroConfig.CACHE_EVENTOS_COM_ERRO;
import static br.ferro.ticket.catalog.infra.config.CacheComErroConfig.CACHE_EVENTO_COM_ERRO;
import static br.ferro.ticket.catalog.infra.config.CacheComErroConfig.CACHE_MANAGER_COM_ERRO;

import br.ferro.ticket.catalog.app.dto.EventoRequestDTO;
import br.ferro.ticket.catalog.app.dto.EventoResponseDTO;
import br.ferro.ticket.catalog.app.exception.ResourceNotFoundException;
import br.ferro.ticket.catalog.app.mapper.EventoMapper;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.repository.EventoRepository;
import br.ferro.ticket.catalog.infra.config.KafkaTopics;
import br.ferro.ticket.catalog.infra.messaging.OutboxPublisher;
import java.util.List;
import java.util.UUID;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// ⚠️ Com erro de propósito, e só nos testes (capítulos 2 e 3 do caderno): apaga a cópia quando o
// dado muda, o que só basta com uma requisição de cada vez. A aplicação usa o EventoService.
@Service
@CacheConfig(cacheManager = CACHE_MANAGER_COM_ERRO)
public class EventoServiceComErro {

  private final EventoRepository eventoRepository;
  private final EventoMapper eventoMapper;
  private final OutboxPublisher outboxPublisher;

  public EventoServiceComErro(
      EventoRepository eventoRepository,
      EventoMapper eventoMapper,
      OutboxPublisher outboxPublisher) {
    this.eventoRepository = eventoRepository;
    this.eventoMapper = eventoMapper;
    this.outboxPublisher = outboxPublisher;
  }

  @Transactional
  @CacheEvict(value = CACHE_EVENTOS_COM_ERRO, allEntries = true)
  public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) {
    Evento evento = eventoMapper.toEntity(eventoRequestDTO);
    evento.definirTiposIngresso(evento.getTiposIngresso());
    Evento eventoSalvo = eventoRepository.save(evento);
    EventoResponseDTO responseDTO = eventoMapper.toResponseDTO(eventoSalvo);

    outboxPublisher.registrar(KafkaTopics.EVENTO_CRIADO, responseDTO);

    return responseDTO;
  }

  @Transactional(readOnly = true)
  @Cacheable(value = CACHE_EVENTOS_COM_ERRO)
  public List<EventoResponseDTO> listarEventos() {
    return eventoRepository.findAllWithTiposIngresso().stream()
        .map(eventoMapper::toResponseDTO)
        .toList();
  }

  @Transactional(readOnly = true)
  @Cacheable(value = CACHE_EVENTO_COM_ERRO, key = "#id")
  public EventoResponseDTO buscarEventoPorId(UUID id) {
    return eventoRepository
        .findByIdWithTiposIngresso(id)
        .map(eventoMapper::toResponseDTO)
        .orElseThrow(() -> new ResourceNotFoundException("Evento não encontrado com o ID: " + id));
  }

  @Transactional
  @Caching(
      evict = {
        @CacheEvict(value = CACHE_EVENTO_COM_ERRO, key = "#id"),
        @CacheEvict(value = CACHE_EVENTOS_COM_ERRO, allEntries = true)
      })
  public void removerEvento(UUID id) {
    Evento evento =
        eventoRepository
            .findById(id)
            .orElseThrow(
                () -> new ResourceNotFoundException("Evento não encontrado com o ID: " + id));

    EventoResponseDTO responseDTO = eventoMapper.toResponseDTO(evento);
    eventoRepository.delete(evento);

    outboxPublisher.registrar(KafkaTopics.EVENTO_REMOVIDO, responseDTO);
  }
}
