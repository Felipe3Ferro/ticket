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
│   └── service/          # EventoService (@Transactional: registra o ID + processa)
├── domain/
│   ├── entity/           # MensagemProcessada
│   └── repository/       # MensagemProcessadaRepository (INSERT ... ON CONFLICT DO NOTHING)
└── infra/
    ├── messaging/        # EventoCriadoConsumer (só lê header/payload e delega ao service)
    └── config/           # KafkaTopics, MensagemHeaders (contrato com o catálogo)
```

### Regras do consumer idempotente
- O registro do ID em `mensagens_processadas` e o processamento ficam **na mesma
  transação** (`@Transactional` no service). Se o processamento falhar, o rollback apaga o
  ID e a próxima entrega processa de verdade
- Detectar duplicata com `INSERT ... ON CONFLICT DO NOTHING` (retorno `0`), **nunca**
  capturando `DataIntegrityViolationException`: no PostgreSQL o erro aborta a transação
- Nunca use `save()` para registrar o ID: com ID preenchido ele faz merge (UPDATE) e a
  chave primária não barra a duplicata
- O consumer (`infra/messaging`) não acessa repository: só traduz a mensagem e chama o service
- Dependência Kafka: `spring-boot-starter-kafka`. No Spring Boot 4, só `spring-kafka` não
  ativa a autoconfiguração e o `@KafkaListener` é **ignorado em silêncio**

`KafkaTopics` e `MensagemHeaders` são **cópias** do contrato do `ticket-catalog`. Serviços
não compartilham código; se o contrato mudar, os dois lados mudam juntos.

## 4. Como rodar
```bash
make infra-up        # na raiz
make orders-dev      # ou: cd ticket-orders && ./gradlew bootRun
```
