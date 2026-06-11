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

/**
 * ⚠️ Versão COM ERRO, de propósito, do {@code EventoService}. Existe só nos testes, para os
 * defeitos do capítulo 3 do caderno poderem ser reproduzidos. A aplicação usa o {@code
 * EventoService}; o capítulo 4 mostra a correção.
 *
 * <p>A ideia parece certa: guardar a leitura no cache ({@code @Cacheable}) e apagar a cópia quando
 * o dado muda ({@code @CacheEvict}). Com uma requisição de cada vez, funciona. Sob carga, há três
 * defeitos:
 *
 * <table>
 *   <tr><th>Defeito</th><th>O que acontece</th><th>Como a aplicação resolve</th></tr>
 *   <tr>
 *     <td>1. Leitor atrasado</td>
 *     <td>Uma leitura busca o banco antes da remoção e grava no cache depois do {@code
 *         @CacheEvict}: o evento removido volta para o cache até o TTL</td>
 *     <td>{@code VersaoCache}: troca a versão da chave em vez de apagar a cópia; o leitor
 *         atrasado grava numa chave que ninguém mais lê</td>
 *   </tr>
 *   <tr>
 *     <td>2. Cache antes do commit</td>
 *     <td>Dentro de uma transação maior, o cache é apagado ou gravado na hora, mas o banco só
 *         confirma (ou desfaz) no fim: fica no cache um evento removido ou que nunca existiu</td>
 *     <td>{@code CacheConfig} com {@code transactionAware()} e {@code VersaoCache} trocando a
 *         versão só depois do commit</td>
 *   </tr>
 *   <tr>
 *     <td>3. Redis fora do ar</td>
 *     <td>O {@code GET} no cache lança exceção e a busca falha, mesmo com o evento no banco</td>
 *     <td>{@code CacheConfig.errorHandler()}: trata a falha como miss e lê do banco</td>
 *   </tr>
 * </table>
 *
 * <p>Os defeitos 2 e 3 nascem na configuração ({@code CacheComErroConfig}): o gerenciador não é
 * {@code transactionAware()} e os caches dele não estão entre os que toleram o Redis fora. O
 * defeito 1 nasce aqui, no par {@code @Cacheable} + {@code @CacheEvict}.
 *
 * <p>Provas: {@code CacheComErroConcorrenciaTest} (defeitos 1 e 2) e {@code CacheRedisForaDoArTest}
 * (defeito 3). Os mesmos cenários contra o {@code EventoService} ficam em {@code
 * CacheConcorrenciaTest}.
 */
@Service
// Defeitos 2 e 3: todo cache desta classe usa o gerenciador com erro (ver CacheComErroConfig)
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

  // Os testes usam só buscarEventoPorId e removerEvento. Criar e listar seguem o mesmo padrão
  // (apagar a lista inteira a cada mudança) e têm os mesmos defeitos.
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

  // Lado do LEITOR. O @Cacheable faz GET no Redis; no miss, roda o método (SELECT) e depois faz
  // SET com o resultado. Nada impede que uma remoção aconteça entre o SELECT e o SET.
  //   Defeito 1: se a remoção cair nesse intervalo, o SET grava o evento que acabou de sair.
  //   Defeito 2: dentro de uma transação maior, o SET acontece antes do commit; se ela fizer
  //              rollback, o cache guarda um evento que nunca existiu.
  //   Defeito 3: com o Redis fora, o GET lança exceção e a busca falha em vez de ir ao banco.
  @Transactional(readOnly = true)
  @Cacheable(value = CACHE_EVENTO_COM_ERRO, key = "#id")
  public EventoResponseDTO buscarEventoPorId(UUID id) {
    return eventoRepository
        .findByIdWithTiposIngresso(id)
        .map(eventoMapper::toResponseDTO)
        .orElseThrow(() -> new ResourceNotFoundException("Evento não encontrado com o ID: " + id));
  }

  // Lado de quem ESCREVE. O @CacheEvict apaga a cópia assim que este método termina.
  //   Defeito 1: apagar não impede um leitor que já leu o banco de gravar a cópia de volta.
  //   Defeito 2: se este método roda dentro de uma transação maior, o cache é apagado antes do
  //              commit; outra requisição ainda acha o evento no banco e o grava de novo.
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
