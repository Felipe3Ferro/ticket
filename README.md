# TicketHigh

![Java](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0-6DB33F?style=for-the-badge&logo=spring-boot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15-316192?style=for-the-badge&logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-8-DC382D?style=for-the-badge&logo=redis&logoColor=white)
![Apache Kafka](https://img.shields.io/badge/Apache_Kafka-4.0-231F20?style=for-the-badge&logo=apache-kafka&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9-02303A?style=for-the-badge&logo=gradle&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white)

Plataforma de venda de ingressos em microsserviços, com foco em alta concorrência,
arquitetura event-driven e consistência entre serviços.

---

## Arquitetura

```mermaid
flowchart LR
    Cliente -->|HTTP 8081| Catalog["ticket-catalog"]
    Catalog --> CatalogDB[("ticketdb<br/>5432")]
    Catalog <--> Redis[("Redis")]
    Catalog -->|"Outbox → tickethigh.catalog.evento.criado"| Kafka{{"Kafka"}}
    Kafka -->|"consumer idempotente"| Orders["ticket-orders"]
    Orders --> OrdersDB[("ordersdb<br/>5433")]
```

- **Cada serviço tem seu próprio banco** e só se comunica com os outros via Kafka.
- O catálogo publica com o **Outbox Pattern**: o evento e o bilhete de publicação são
  gravados na mesma transação, e um relay os envia ao Kafka. Nada se perde nem é inventado.
- A entrega é *at-least-once*, então o consumidor descarta duplicatas pelo header
  `mensagem-id`.

---

## Serviços

| Serviço | Pasta | Porta | Banco | Papel |
|---|---|---|---|---|
| `ticket-catalog` | [`ticket-catalog/`](ticket-catalog/) | 8081 | `ticketdb` (5432) | Eventos e tipos de ingresso; publica eventos |
| `ticket-orders` | [`ticket-orders/`](ticket-orders/) | 8082 | `ordersdb` (5433) | Pedidos; v1 consome `evento.criado` |

Cada serviço é um projeto Gradle independente, com seu próprio `gradlew`.

---

## Stack

| Tecnologia      | Versão   | Responsabilidade                          |
|-----------------|----------|-------------------------------------------|
| Java            | 21       | Records, sealed classes, pattern matching |
| Spring Boot     | 4.0      | Framework principal                       |
| PostgreSQL      | 15       | Um banco por serviço                      |
| Redis           | 8        | Cache de leituras (catálogo)              |
| Apache Kafka    | 4.0      | Mensageria assíncrona entre serviços      |
| Flyway          | —        | Migrations de banco de dados              |
| MapStruct       | 1.6      | Mapeamento Entity ↔ DTO                   |
| Gradle          | 9        | Build (um wrapper por serviço)            |

---

## Como rodar

Pré-requisitos: Java 21, Docker e Docker Compose.

```bash
make infra-up      # Postgres (catalog e orders), Redis, Kafka, Prometheus, Grafana
make catalog-dev   # ticket-catalog na porta 8081
make orders-dev    # ticket-orders na porta 8082 (em outro terminal)
make help          # todos os alvos
```

| Infra | Porta | Descrição |
|---|---|---|
| PostgreSQL (catalog) | 5432 | `ticketdb` |
| PostgreSQL (orders) | 5433 | `ordersdb` |
| Redis | 6379 | Cache |
| Kafka | 9092 | Mensageria |
| Prometheus | 9090 | Coleta de métricas |
| Grafana | 3000 | Dashboard de métricas |

---

## API do `ticket-catalog`

Swagger UI com o serviço rodando: `http://localhost:8081/swagger-ui.html`

### Eventos

| Método   | Endpoint                  | Descrição              | Status      |
|----------|---------------------------|------------------------|-------------|
| `POST`   | `/api/v1/eventos`         | Cadastrar evento       | `201`       |
| `GET`    | `/api/v1/eventos`         | Listar eventos         | `200`       |
| `GET`    | `/api/v1/eventos/{id}`    | Buscar evento por ID   | `200 / 404` |
| `DELETE` | `/api/v1/eventos/{id}`    | Remover evento         | `204 / 404` |

### Tipos de Ingresso

| Método   | Endpoint                                        | Descrição                       | Status      |
|----------|-------------------------------------------------|---------------------------------|-------------|
| `POST`   | `/api/v1/eventos/{id}/tipos-ingresso`           | Cadastrar tipo de ingresso      | `201`       |
| `GET`    | `/api/v1/eventos/{id}/tipos-ingresso`           | Listar tipos de um evento       | `200 / 404` |
| `GET`    | `/api/v1/eventos/{id}/tipos-ingresso/{tipoId}`  | Buscar tipo por ID              | `200 / 404` |
| `DELETE` | `/api/v1/eventos/{id}/tipos-ingresso/{tipoId}`  | Remover tipo de ingresso        | `204 / 404` |

---

## Tópicos Kafka

| Tópico | Produtor | Consumidor | Publicado quando |
|---|---|---|---|
| `tickethigh.catalog.evento.criado` | `ticket-catalog` (via Outbox) | `ticket-orders` | Ao cadastrar um evento |

---

## Testes

```bash
make test-all                                   # todos os serviços
cd ticket-catalog && ./gradlew spotlessCheck    # verifica formatação
cd ticket-catalog && ./gradlew spotlessApply    # corrige formatação
```

---

## Documentação

Comece por [`docs/00-LEIA-PRIMEIRO.md`](docs/00-LEIA-PRIMEIRO.md): arquitetura de cada
serviço, problemas estudados (dual-write, acoplamento, leitura sob carga) e teoria de Kafka.

As regras de código e de commits estão no [`CLAUDE.md`](CLAUDE.md).
