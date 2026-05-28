package br.ferro.ticket.catalog.app.service;

import br.ferro.ticket.catalog.app.exception.EstoqueInsuficienteException;
import br.ferro.ticket.catalog.app.exception.ResourceNotFoundException;
import br.ferro.ticket.catalog.domain.entity.TipoIngresso;
import br.ferro.ticket.catalog.domain.repository.TipoIngressoRepository;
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
  // vendem (lost update). Será substituído pelas versões corretas.
  @Transactional
  public void reservarIngenuo(UUID tipoIngressoId, int quantidade) {

    TipoIngresso tipo =
        tipoIngressoRepository
            .findById(tipoIngressoId)
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Tipo de ingresso não encontrado com o ID: " + tipoIngressoId));

    if (tipo.getQuantidadeDisponivel() < quantidade) {
      throw new EstoqueInsuficienteException(
          "Estoque insuficiente para o tipo de ingresso: " + tipoIngressoId);
    }

    tipo.setQuantidadeDisponivel(tipo.getQuantidadeDisponivel() - quantidade);
    tipoIngressoRepository.save(tipo);
  }

  // Lock pessimista: o SELECT já trava a linha (FOR UPDATE) até o commit. Correto, mas a
  // trava dura enquanto o Java confere e grava, então sob carga forma fila.
  @Transactional
  public void reservarComLock(UUID tipoIngressoId, int quantidade) {
    TipoIngresso tipo =
        tipoIngressoRepository
            .buscarParaReserva(tipoIngressoId)
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Tipo de ingresso não encontrado com o ID: " + tipoIngressoId));

    if (tipo.getQuantidadeDisponivel() < quantidade) {
      throw new EstoqueInsuficienteException(
          "Estoque insuficiente para o tipo de ingresso: " + tipoIngressoId);
    }

    tipo.setQuantidadeDisponivel(tipo.getQuantidadeDisponivel() - quantidade);
    tipoIngressoRepository.save(tipo);
  }

  // UPDATE condicional: a regra "tem estoque?" vai dentro do comando. A trava da linha dura
  // só o tempo do UPDATE, sem nenhum código Java no meio.
  @Transactional
  public void reservarAtomico(UUID tipoIngressoId, int quantidade) {
    int linhasAfetadas = tipoIngressoRepository.baixarEstoque(tipoIngressoId, quantidade);

    if (linhasAfetadas == 0) {
      // Só no caminho de recusa: distingue "não existe" de "acabou o estoque".
      if (!tipoIngressoRepository.existsById(tipoIngressoId)) {
        throw new ResourceNotFoundException(
            "Tipo de ingresso não encontrado com o ID: " + tipoIngressoId);
      }
      throw new EstoqueInsuficienteException(
          "Estoque insuficiente para o tipo de ingresso: " + tipoIngressoId);
    }
  }
}
