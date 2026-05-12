# Consumer idempotente — Arquitetura real no `ticket-orders`

Estado do código em 2026-10-22. Como o `ticket-orders` consome
`tickethigh.catalog.evento.criado` processando cada mensagem uma única vez. O **porquê**
está em [PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md](../../problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md).

---

## 0. Glossário

| Termo | O que é |
|---|---|
| **Consumer group** | `ticket-orders-group`: identifica o leitor; o Kafka guarda por grupo até onde ele já leu (offset). |
| **Idempotência** | Processar a mesma mensagem uma ou várias vezes produz o mesmo resultado. |
| **`DefaultErrorHandler`** | Tratador padrão do Spring Kafka: reentrega a mensagem que falhou, até 10 vezes no total. |

---

## 1. Componentes e onde vivem no código

```mermaid
flowchart LR
    K{{"Kafka<br/>evento.criado"}} --> C["EventoCriadoConsumer<br/>@KafkaListener"]
    C -->|"processarEventoCriado(id, payload)"| S["EventoService<br/>@Transactional"]
    S -->|"registrarSeNova(id)"| R["MensagemProcessadaRepository<br/>Propagation.MANDATORY"]
    R -->|"INSERT ... ON CONFLICT DO NOTHING"| DB[("ordersdb<br/>mensagens_processadas")]
```

- O consumer só lê o header `mensagem-id` e o payload; não acessa o banco.
- `MANDATORY`: o registro só roda dentro da transação do service.

---

## 2. Decisão por mensagem

```mermaid
flowchart TD
    A["Mensagem chega"] --> B["Abre transação"]
    B --> C{"registrarSeNova(id)"}
    C -->|"0: já existia"| D["WARN duplicata<br/>retorna normal"] --> E["Commit: Kafka avança o offset"]
    C -->|"1: inseriu"| F{"Processa"}
    F -->|ok| E
    F -->|erro| G["Rollback: o ID some"] --> H["DefaultErrorHandler reentrega<br/>(até 10x)"]
    H --> A
```

Retornar sem exceção é o que o Spring Kafka entende como sucesso; lançar exceção dispara a
reentrega.

---

## 3. Tabela `mensagens_processadas` (migration V1)

| Coluna | Para quê |
|---|---|
| `id` (UUID, PK) | ID do bilhete do catálogo, vindo do header `mensagem-id`. A PK impede dois registros iguais, mesmo com consumers concorrentes. |
| `processado_em` | Quando foi processada. |

---

## 4. Configuração declarada

| Item | Valor | Arquivo |
|---|---|---|
| Dependência | `spring-boot-starter-kafka` (no Boot 4, sem o starter o listener é ignorado) | `build.gradle` |
| `group-id` | `ticket-orders-group` | `application.yml` |
| `auto-offset-reset` | `earliest` (grupo novo lê o tópico desde o início) | `application.yml` |
| Retentativas | padrão do `DefaultErrorHandler`: 10 no total, sem intervalo | — |
| Mensagem que esgota as tentativas | **pulada** (sem Dead Letter Topic ainda) | — |

---

## Relacionados
- [PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md](../../problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md) — o problema e as armadilhas
- [../ticket-catalog/outbox.md](../ticket-catalog/outbox.md) — de onde vêm as mensagens (e as duplicatas)
