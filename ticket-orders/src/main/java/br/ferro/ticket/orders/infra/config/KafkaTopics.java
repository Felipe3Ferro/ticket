package br.ferro.ticket.orders.infra.config;

// Contrato com o ticket-catalog, duplicado de propósito: serviços não compartilham código.
// Se o catálogo mudar o nome do tópico, este valor precisa mudar junto.
public final class KafkaTopics {

  public static final String EVENTO_CRIADO = "tickethigh.catalog.evento.criado";

  // Dead Letter Topic: é do orders, não faz parte do contrato com o catálogo.
  public static final String EVENTO_CRIADO_DLT = EVENTO_CRIADO + ".DLT";

  private KafkaTopics() {}
}
