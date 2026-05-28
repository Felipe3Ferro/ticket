package br.ferro.ticket.catalog.app.dto;

import java.util.UUID;

// Payload dos tópicos tipo_ingresso.criado/removido: o TipoIngressoResponseDTO sozinho não
// carrega o eventoId (ele não existe na resposta HTTP de /eventos/{eventoId}/tipos-ingresso,
// que já tem o ID na URL), mas quem consome o evento no Kafka precisa saber a qual evento o
// tipo de ingresso pertence.
public record TipoIngressoEventoDTO(UUID eventoId, TipoIngressoResponseDTO tipoIngresso) {}
