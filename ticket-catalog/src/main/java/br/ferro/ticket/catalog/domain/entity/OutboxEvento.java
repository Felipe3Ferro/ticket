package br.ferro.ticket.catalog.domain.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "outbox_eventos")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEvento {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  private String topico;

  @JdbcTypeCode(SqlTypes.JSON)
  private String payload;

  @CreationTimestamp private LocalDateTime criadoEm;

  private LocalDateTime enviadoEm;

  public void marcarComoEnviado() {
    this.enviadoEm = LocalDateTime.now();
  }
}
