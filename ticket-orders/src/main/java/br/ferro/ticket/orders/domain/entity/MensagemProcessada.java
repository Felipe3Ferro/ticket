package br.ferro.ticket.orders.domain.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "mensagens_processadas")
@Data
@NoArgsConstructor
public class MensagemProcessada {

  @Id private UUID id;

  private LocalDateTime processadoEm;
}
