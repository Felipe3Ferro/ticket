# CLAUDE.md — `ticket-catalog`

Contexto específico do serviço de catálogo. As regras comuns (stack, testes, git, docs)
estão no [`CLAUDE.md` da raiz](../CLAUDE.md) e valem aqui também.

## 1. Contexto de Negócio

Este serviço é o **microsserviço de catálogo** da plataforma **TicketHigh**: mostra o que
está à venda, por quanto e quantos restam. A compra em si é de outro serviço.

Entidades centrais:

- `Evento` — representa um show, festival ou jogo. Possui data e local.
- `TipoIngresso` — categoria de ingresso de um setor do evento, com preço e
  `quantidade_disponivel` (o estoque daquela categoria).
- `OutboxEvento` — bilhete de evento a publicar no Kafka (Outbox Pattern).

> ⚠️ **Foco crítico:** evite queries N+1 a todo custo. Use fetch joins onde necessário.
> A alta concorrência é o cenário de produção — otimize sempre para leitura em escala.

## 2. Dados do serviço

| Item              | Valor                                                    |
|-------------------|----------------------------------------------------------|
| Porta             | 8081 (Swagger em `/swagger-ui.html`)                     |
| Banco             | `ticketdb` em `localhost:5432`                           |
| Cache             | Redis (`CacheConstants`)                                 |
| Publica           | `evento.criado`, `evento.removido`, `tipo_ingresso.criado`, `tipo_ingresso.removido` (todos via `OutboxRelay`, nomes completos em `KafkaTopics`) |
| Consome           | nada                                                     |

## 3. Estrutura de Pacotes
```
br.ferro.ticket.catalog
├── app/
│   ├── controller/       # EventoController, TipoIngressoController
│   ├── dto/              # Records de entrada e saída
│   ├── exception/        # GlobalExceptionHandler + ErroResponse
│   ├── mapper/           # EventoMapper, TipoIngressoMapper (MapStruct)
│   └── service/          # EventoService, TipoIngressoService
├── domain/
│   ├── entity/           # Evento, TipoIngresso, OutboxEvento
│   └── repository/       # Interfaces Spring Data JPA
└── infra/
    ├── messaging/        # EventoProducer, OutboxPublisher, OutboxRelay
    └── config/           # Kafka, Redis, OpenAPI, Scheduling, KafkaTopics, MensagemHeaders
```

## 4. Como rodar
```bash
make infra-up        # na raiz
make catalog-dev     # ou: cd ticket-catalog && ./gradlew bootRun
```
