package br.ferro.ticket.catalog.app.service;

import br.ferro.ticket.catalog.app.exception.EstoqueInsuficienteException;
import br.ferro.ticket.catalog.app.exception.ResourceNotFoundException;
import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import br.ferro.ticket.catalog.domain.repository.TipoIngressoRepository;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EstoqueService {

  private final TipoIngressoRepository tipoIngressoRepository;

  // ⚠️ Ingênuo de propósito (etapa 1 do roteiro): lê, confere em Java, subtrai e grava.
  // O SELECT não trava a linha, então duas transações leem o mesmo estoque e as duas
  // vendem (lost update). Fica aqui para o EstoqueConcorrenciaTest provar a falha.
  @Transactional
  public void reservarIngenuo(UUID tipoIngressoId, int quantidade) {
    baixar(tipoIngressoRepository.findById(tipoIngressoId), tipoIngressoId, quantidade);
  }

  // reservarComLock e reservarAtomico estão CORRETOS: dá para usar um ou outro. A diferença é
  // o custo (tempo de trava, comandos no banco), comparado no capítulo 10 do caderno.

  // Lock pessimista: o SELECT já trava a linha (FOR UPDATE) até o commit. A trava dura
  // enquanto o Java confere e grava, então sob carga forma mais fila.
  @Transactional
  public void reservarComLock(UUID tipoIngressoId, int quantidade) {
    baixar(tipoIngressoRepository.buscarParaReserva(tipoIngressoId), tipoIngressoId, quantidade);
  }

  // UPDATE condicional: a regra "tem estoque?" vai dentro do comando. A trava da linha vai do
  // UPDATE ao commit, sem nenhum código Java no meio, então dura menos.
  @Transactional
  public void reservarAtomico(UUID tipoIngressoId, int quantidade) {
    if (tipoIngressoRepository.baixarEstoque(tipoIngressoId, quantidade) == 0) {
      // Só no caminho de recusa: distingue "não existe" de "acabou o estoque".
      throw tipoIngressoRepository.existsById(tipoIngressoId)
          ? semEstoque(tipoIngressoId)
          : naoEncontrado(tipoIngressoId);
    }
  }

  // Confere e subtrai em Java: só é seguro se a leitura tiver travado a linha.
  private void baixar(Optional<TipoIngresso> lido, UUID id, int quantidade) {
    TipoIngresso tipo = lido.orElseThrow(() -> naoEncontrado(id));
    if (tipo.getQuantidadeDisponivel() < quantidade) {
      throw semEstoque(id);
    }
    tipo.setQuantidadeDisponivel(tipo.getQuantidadeDisponivel() - quantidade);
    tipoIngressoRepository.save(tipo);
  }

  private ResourceNotFoundException naoEncontrado(UUID id) {
    return new ResourceNotFoundException("Tipo de ingresso não encontrado com o ID: " + id);
  }

  private EstoqueInsuficienteException semEstoque(UUID id) {
    return new EstoqueInsuficienteException("Estoque insuficiente para o tipo de ingresso: " + id);
  }
}
