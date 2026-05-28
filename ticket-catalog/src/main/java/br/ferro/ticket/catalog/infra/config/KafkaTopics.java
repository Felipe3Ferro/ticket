package br.ferro.ticket.catalog.infra.config;

public final class KafkaTopics {

  public static final String EVENTO_CRIADO = "tickethigh.catalog.evento.criado";
  public static final String EVENTO_REMOVIDO = "tickethigh.catalog.evento.removido";
  public static final String TIPO_INGRESSO_CRIADO = "tickethigh.catalog.tipo_ingresso.criado";
  public static final String TIPO_INGRESSO_REMOVIDO = "tickethigh.catalog.tipo_ingresso.removido";

  private KafkaTopics() {}
}
