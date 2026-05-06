package br.ferro.ticket.orders.infra.config;

// Contrato com o ticket-catalog, duplicado de propósito: serviços não compartilham código.
// Se o catálogo mudar o nome do tópico, este valor precisa mudar junto.
public final class KafkaTopics {

  public static final String EVENTO_CRIADO = "tickethigh.catalog.evento.criado";

  private KafkaTopics() {}
}
