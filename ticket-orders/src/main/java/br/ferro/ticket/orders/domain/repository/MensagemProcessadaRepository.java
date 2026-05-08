package br.ferro.ticket.orders.domain.repository;

import br.ferro.ticket.orders.domain.entity.MensagemProcessada;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface MensagemProcessadaRepository extends JpaRepository<MensagemProcessada, UUID> {

  // Devolve 1 se o ID é novo e 0 se já existia. ON CONFLICT DO NOTHING evita a exceção de
  // chave duplicada, que abortaria a transação inteira no PostgreSQL. MANDATORY: só faz
  // sentido dentro da mesma transação do processamento.
  @Modifying
  @Transactional(propagation = Propagation.MANDATORY)
  @Query(
      value = "INSERT INTO mensagens_processadas (id) VALUES (:id) ON CONFLICT (id) DO NOTHING",
      nativeQuery = true)
  int registrarSeNova(@Param("id") UUID id);
}
