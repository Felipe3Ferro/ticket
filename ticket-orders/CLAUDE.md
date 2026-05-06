# CLAUDE.md — `ticket-orders`

Contexto específico do serviço de pedidos. As regras comuns (stack, testes, git, docs)
estão no [`CLAUDE.md` da raiz](../CLAUDE.md) e valem aqui também.

## 1. Contexto de Negócio

Serviço de **pedidos** da plataforma **TicketHigh**. Na v1 ele só **reage** aos eventos do
catálogo: consome `evento.criado` de forma idempotente. Pedidos, compra e reserva de
estoque virão nas próximas versões.

> ⚠️ **Foco crítico:** a entrega do Kafka é at-least-once. Todo consumer deste serviço
> **precisa** ser idempotente: a mesma mensagem pode chegar mais de uma vez.

## 2. Dados do serviço

| Item              | Valor                                                    |
|-------------------|----------------------------------------------------------|
| Porta             | 8082                                                     |
| Banco             | `ordersdb` em `localhost:5433` (container `postgres-orders`) |
| Publica           | nada (ainda)                                             |
| Consome           | `tickethigh.catalog.evento.criado`                       |
| Idempotência      | tabela `mensagens_processadas` (PK = header `mensagem-id`) |

## 3. Estrutura de Pacotes
```
br.ferro.ticket.orders
├── app/
│   └── service/          # Lógica de negócio (a criar)
├── domain/
│   ├── entity/           # Entidades JPA (a criar)
│   └── repository/       # Interfaces Spring Data JPA (a criar)
└── infra/
    ├── messaging/        # Consumers Kafka (a criar)
    └── config/           # KafkaTopics, MensagemHeaders (contrato com o catálogo)
```

`KafkaTopics` e `MensagemHeaders` são **cópias** do contrato do `ticket-catalog`. Serviços
não compartilham código; se o contrato mudar, os dois lados mudam juntos.

## 4. Como rodar
```bash
make infra-up        # na raiz
make orders-dev      # ou: cd ticket-orders && ./gradlew bootRun
```
