package br.ferro.ticket.catalog.domain.repository;

import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TipoIngressoRepository extends JpaRepository<TipoIngresso, UUID> {

  // SELECT ... FOR UPDATE: trava a linha até o fim da transação. Quem tentar ler do mesmo
  // jeito espera, então a conferência do estoque nunca usa um valor já desatualizado.
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from TipoIngresso t where t.id = :id")
  Optional<TipoIngresso> buscarParaReserva(@Param("id") UUID id);

  // Confere e subtrai no mesmo comando: o banco avalia o WHERE já com a linha travada.
  // Retorna as linhas afetadas: 0 significa que não havia estoque suficiente.
  @Modifying
  @Query(
      "update TipoIngresso t set t.quantidadeDisponivel = t.quantidadeDisponivel - :quantidade "
          + "where t.id = :id and t.quantidadeDisponivel >= :quantidade")
  int baixarEstoque(@Param("id") UUID id, @Param("quantidade") int quantidade);

  List<TipoIngresso> findAllByEventoId(UUID eventoId);

  Optional<TipoIngresso> findByIdAndEventoId(UUID id, UUID eventoId);
}
