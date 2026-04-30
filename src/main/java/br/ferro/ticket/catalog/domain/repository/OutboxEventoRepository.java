package br.ferro.ticket.catalog.domain.repository;

import br.ferro.ticket.catalog.domain.entity.OutboxEvento;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxEventoRepository extends JpaRepository<OutboxEvento, UUID> {

  List<OutboxEvento> findByEnviadoEmIsNullOrderByCriadoEmAsc(Pageable pageable);
}
