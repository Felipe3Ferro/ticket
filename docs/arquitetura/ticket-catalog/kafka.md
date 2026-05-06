# Kafka — Arquitetura real no `ticket-catalog`

Estado do código em 2026-10-21. O catálogo só **publica**; quem consome é o
`ticket-orders`. Cluster: 1 broker único (`docker-compose.yml`, KRaft,
`KAFKA_PROCESS_ROLES: broker,controller`, `replication factor = 1`). O que vai para o
Kafka passa antes pela outbox: ver [outbox.md](outbox.md).

---

## 0. Glossário — o que é cada peça

| Termo | O que é |
|---|---|
| **Broker** | Processo do Kafka que recebe, grava e entrega mensagens. Neste projeto, só existe 1. |
| **Tópico (topic)** | Categoria nomeada de mensagens (ex: `tickethigh.catalog.evento.criado`). |
| **Partição** | A fila real dentro do tópico — um log *append-only*, com offsets próprios. Este projeto usa 1. |
| **Producer** | Quem **escreve** no tópico. Aqui: `EventoProducer`, chamado só pelo `OutboxRelay`. |
| **Header** | Metadado da mensagem, fora do conteúdo. Aqui: `mensagem-id` com o ID do bilhete. |
| **Controller (KRaft)** | Papel do broker que conhece o estado do cluster, sem ZooKeeper. |

---

## 1. Componentes e onde vivem no código

```mermaid
flowchart LR
    Relay["OutboxRelay"] -->|"enviar(topico, id, payload)"| Prod["EventoProducer"]
    Prod -->|"ProducerRecord + header mensagem-id"| Broker["Kafka Broker<br/>(node-id 1)"]
    Broker -->|"tickethigh.catalog.evento.criado"| Orders["ticket-orders<br/>(outro serviço)"]

    classDef cfg fill:#00000000,stroke-dasharray: 3 3
    KC["KafkaConfig<br/>ProducerFactory + KafkaTemplate&lt;String,String&gt;"]:::cfg -.configura.-> Prod
    KT["KafkaTopics / MensagemHeaders"]:::cfg -.constantes.-> Relay
```

- Único ponto de publicação: `OutboxRelay` → `EventoProducer`. Nenhum service chama o Kafka.
- O catálogo **não tem** `@KafkaListener` nem configuração de consumer.

---

## 2. Linha do tempo — `POST /eventos` até o broker

```mermaid
sequenceDiagram
    participant Cliente
    participant Service as EventoService
    participant PG as ticketdb
    participant Relay as OutboxRelay
    participant Broker as Kafka Broker

    Cliente->>Service: POST /eventos
    Service->>PG: evento + bilhete (mesma transação)
    Service-->>Cliente: 201 Created (não espera o Kafka)
    loop a cada 1s
        Relay->>PG: bilhetes pendentes
        Relay->>Broker: send(record) e espera o ack
        Broker-->>Relay: ack
        Relay->>PG: enviado_em = now()
    end
```

A resposta HTTP sai antes de qualquer contato com o Kafka; o relay publica em segundo plano.

---

## 3. Serialização — uma única vez

```mermaid
flowchart LR
    DTO["EventoResponseDTO"] -->|"OutboxPublisher<br/>ObjectMapper (tools.jackson)"| JSON[("payload JSONB<br/>outbox_eventos")]
    JSON -->|"StringSerializer<br/>(texto como está)"| Topico["tickethigh.catalog.evento.criado"]
```

| Lado | Key | Value | Por quê |
|---|---|---|---|
| Producer (`KafkaConfig`) | `StringSerializer` | `StringSerializer` | O payload já é JSON; um `JacksonJsonSerializer` o embrulharia em aspas (duplo encoding). |

---

## 4. Configuração declarada

| Item | Valor | Arquivo |
|---|---|---|
| `bootstrap-servers` | `localhost:9092` (host) / `kafka:29092` (container) | `application.yml`, `docker-compose.yml` |
| Tópico | `tickethigh.catalog.evento.criado` | `KafkaTopics.EVENTO_CRIADO` |
| Header de ID | `mensagem-id` | `MensagemHeaders.ID_MENSAGEM` |
| Timeout do ack no relay | 10 s | `OutboxRelay.TIMEOUT_CONFIRMACAO_SEGUNDOS` |
| Partições / replication factor | 1 / 1 | default do broker / `docker-compose.yml` |
| `acks`, `enable.idempotence` | **não configurados** | comentados em `KafkaConfig` |

---

## 5. O que está conectado hoje vs. o que não está

| Fluxo | Status |
|---|---|
| `criarEvento()` → outbox → Kafka | ✅ publica via `OutboxRelay` |
| `removerEvento()` → Kafka | ❌ não publica |
| `TipoIngressoService` (adicionar/remover) → Kafka | ❌ não publica |
| Consumer | ➡️ fica no `ticket-orders` |

---

## Relacionados
- [outbox.md](outbox.md) — tabela, relay e garantias
- [../../kafka-arquitetura-cluster.md](../../kafka-arquitetura-cluster.md) — teoria geral de Kafka
