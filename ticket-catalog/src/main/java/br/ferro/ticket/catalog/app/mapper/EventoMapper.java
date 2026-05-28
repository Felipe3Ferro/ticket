package br.ferro.ticket.catalog.app.mapper;

import br.ferro.ticket.catalog.app.dto.EventoRequestDTO;
import br.ferro.ticket.catalog.app.dto.EventoResponseDTO;
import br.ferro.ticket.catalog.app.dto.TipoIngressoRequestDTO;
import br.ferro.ticket.catalog.app.dto.TipoIngressoResponseDTO;
import br.ferro.ticket.catalog.domain.entity.Evento;
import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

// Sem "uses = TipoIngressoMapper": com ele o MapStruct injeta o outro mapper e o código gerado
// ganha @Autowired (campo ou construtor), que o editor sinaliza. Os dois métodos de
// TipoIngresso abaixo mapeiam a lista de ingressos do evento e repetem as regras do
// TipoIngressoMapper: ao mudar o mapeamento de TipoIngresso, altere os dois.
@Mapper(componentModel = "spring")
public interface EventoMapper {

  @Mapping(target = "id", ignore = true)
  @Mapping(target = "tiposIngresso", source = "tiposIngresso")
  Evento toEntity(EventoRequestDTO eventoRequestDTO);

  EventoResponseDTO toResponseDTO(Evento evento);

  @Mapping(target = "id", ignore = true)
  @Mapping(target = "evento", ignore = true)
  TipoIngresso toTipoIngresso(TipoIngressoRequestDTO tipoIngressoRequestDTO);

  TipoIngressoResponseDTO toTipoIngressoResponseDTO(TipoIngresso tipoIngresso);
}
