# Outbox — Arquitetura real no `ticket-catalog`

Estado do código em 2026-10-21. Como o catálogo publica eventos sem dual-write. O
**porquê** está em [PROBLEMA_DUAL_WRITE.md](../../problemas/PROBLEMA_DUAL_WRITE.md); o
envio ao broker está em [kafka.md](kafka.md).

---

## 0. Glossário

| Termo | O que é |
|---|---|
| **Bilhete** | Uma linha de `outbox_eventos`: "falta avisar o Kafka sobre este fato". |
| **Relay** | `OutboxRelay`: lê os bilhetes pendentes, publica e marca como enviados. Também chamado de *polling publisher*. |
| **At-least-once** | Entrega "pelo menos uma vez": nunca perde, mas pode duplicar. |

---

## 1. Componentes e onde vivem no código

```mermaid
flowchart LR
    Svc["EventoService.criarEvento()<br/>@Transactional"] -->|"save(evento)"| PG[(ticketdb)]
    Svc -->|"registrar(EVENTO_CRIADO, dto)"| Pub["OutboxPublisher<br/>Propagation.MANDATORY"]
    Pub -->|"INSERT bilhete<br/>(payload = JSON do DTO)"| PG
    Relay["OutboxRelay<br/>@Scheduled(fixedDelay = 1000)"] -->|"1. pendentes, até 100"| PG
    Relay -->|"2. enviar(topico, id, payload)"| Prod["EventoProducer"]
    Prod --> K["Kafka"]
    Relay -->|"3. marcarComoEnviado()"| PG
```

- Evento e bilhete são gravados na **mesma transação**: ou existem os dois, ou nenhum.
- `Propagation.MANDATORY`: `registrar` falha se for chamado fora de uma transação.

---

## 2. Tabela `outbox_eventos` (migration V3)

| Coluna | Para quê |
|---|---|
| `id` (UUID) | Identifica o bilhete; viaja no header `mensagem-id` para o consumer descartar duplicatas. |
| `topico` | Destino, vindo de `KafkaTopics`. |
| `payload` (JSONB) | `EventoResponseDTO` serializado **uma única vez** pelo `OutboxPublisher`. |
| `criado_em` | Ordem de envio (mais antigo primeiro). |
| `enviado_em` | `NULL` = pendente; preenchido só após a confirmação do broker. |

Índice parcial `idx_outbox_eventos_pendentes (criado_em) WHERE enviado_em IS NULL`: só os
pendentes ficam no índice, então a consulta a cada segundo custa quase nada.

---

## 3. Um ciclo do relay

```mermaid
flowchart TD
    A["Busca até 100 pendentes<br/>ORDER BY criado_em"] --> B{Algum?}
    B -->|não| Z[Fim do ciclo]
    B -->|sim| C["Envia o próximo e espera o ack<br/>(timeout 10s)"]
    C --> D{Confirmou?}
    D -->|sim| E["marcarComoEnviado() + save"] --> F{Restam bilhetes?}
    F -->|sim| C
    F -->|não| Z
    D -->|"não (erro ou timeout)"| G["WARN e para o ciclo<br/>(preserva a ordem)"] --> Z
```

O `.get(timeout)` bloqueia de propósito: o relay roda numa thread de segundo plano, então
esperar o broker não atrasa nenhuma requisição.

---

## 4. Garantias e custo

| Situação | Resultado |
|---|---|
| Commit do evento falha | Bilhete também é desfeito: nada é publicado. |
| Kafka fora do ar | Bilhetes acumulam e saem quando ele voltar. |
| Relay cai entre o ack e o `save` | O bilhete é **reenviado**: duplicata no Kafka. |

A duplicata é o preço do at-least-once. Quem trata é o consumer, no `ticket-orders`,
descartando IDs já vistos em `mensagens_processadas`.

---

## Relacionados
- [PROBLEMA_DUAL_WRITE.md](../../problemas/PROBLEMA_DUAL_WRITE.md) — o problema que o Outbox resolve
- [kafka.md](kafka.md) — producer, serialização e header
