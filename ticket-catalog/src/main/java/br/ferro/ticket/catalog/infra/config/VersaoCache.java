package br.ferro.ticket.catalog.infra.config;

import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Chave com versão: cada evento (e a lista) tem um contador no Redis, e a chave do cache leva o
// número atual. Invalidar é somar 1. Um leitor atrasado grava na chave da versão antiga, que
// ninguém mais lê. A cópia antiga não é apagada: sai sozinha pelo TTL.
@Slf4j
@Component
@RequiredArgsConstructor
public class VersaoCache {

  private static final String PREFIXO_CONTADOR = "versao::evento::";
  private static final String CONTADOR_LISTA = "versao::eventos";
  // Precisa ser bem maior que o TTL do cache: se o contador voltasse a zero antes, uma cópia
  // antiga da versão 0 voltaria a ser lida.
  private static final Duration VALIDADE_CONTADOR = Duration.ofDays(1);

  private final StringRedisTemplate redis;

  /**
   * Monta a chave do cache de um evento, com a versão atual.
   *
   * @param eventoId id do evento
   * @return {@code <id>:v<n>}; com o Redis fora, {@code <id>:sem-redis-<aleatório>}, que força a
   *     leitura no banco
   */
  public String chaveDoEvento(UUID eventoId) {
    return eventoId + ":" + lerVersaoAtual(PREFIXO_CONTADOR + eventoId);
  }

  /**
   * Monta a chave do cache da lista de eventos, com a versão atual.
   *
   * @return {@code v<n>}; com o Redis fora, {@code sem-redis-<aleatório>}, que força a leitura no
   *     banco
   */
  public String chaveDaListaDeEventos() {
    return lerVersaoAtual(CONTADOR_LISTA);
  }

  /**
   * Depois do commit, soma 1 na versão do evento e na da lista. Usado quando um evento que já
   * existe muda: a lista também o contém.
   *
   * @param eventoId id do evento que mudou
   */
  public void invalidarEventoELista(UUID eventoId) {
    executarAposCommit(
        () -> {
          incrementarVersao(PREFIXO_CONTADOR + eventoId);
          incrementarVersao(CONTADOR_LISTA);
        });
  }

  /**
   * Depois do commit, soma 1 só na versão da lista. Usado para um evento novo, que ainda não tem
   * cópia própria no cache.
   */
  public void invalidarListaDeEventos() {
    executarAposCommit(() -> incrementarVersao(CONTADOR_LISTA));
  }

  /**
   * Lê um contador de versão no Redis.
   *
   * @param contador nome do contador no Redis
   * @return {@code v<n>}, ou {@code v0} se o contador não existe; com o Redis fora, um texto
   *     aleatório, porque uma chave inédita força a ida ao banco
   */
  private String lerVersaoAtual(String contador) {
    try {
      String versao = redis.opsForValue().get(contador);
      return "v" + (versao == null ? "0" : versao);
    } catch (RuntimeException e) {
      log.warn("Redis indisponível ao ler {}: lendo do banco", contador, e);
      return "sem-redis-" + UUID.randomUUID();
    }
  }

  /**
   * Executa a ação depois do commit; sem transação aberta, executa na hora; no rollback, não
   * executa. Antes do commit, outra requisição ainda lê o dado antigo no banco: trocar a versão
   * ali faria essa leitura gravar o dado antigo já na versão nova.
   *
   * @param acao o que executar
   */
  private void executarAposCommit(Runnable acao) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      acao.run();
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            acao.run();
          }
        });
  }

  /**
   * Soma 1 no contador e renova a validade dele por 1 dia. A falha só vai para o log: o banco já
   * confirmou, e responder erro diria que nada foi salvo.
   *
   * @param contador nome do contador no Redis
   */
  private void incrementarVersao(String contador) {
    try {
      redis.opsForValue().increment(contador);
      redis.expire(contador, VALIDADE_CONTADOR);
    } catch (RuntimeException e) {
      log.error("Falha ao trocar {}: o cache pode ficar velho até o TTL", contador, e);
    }
  }
}
