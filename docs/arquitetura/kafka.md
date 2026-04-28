# Kafka — Arquitetura real no `ticket-catalog`

Estado do código em 2026-08-11. Cluster: 1 broker único (`docker-compose.yml`, KRaft,
`KAFKA_PROCESS_ROLES: broker,controller`, `replication factor = 1`). Não há múltiplos
brokers neste ambiente — os diagramas abaixo refletem essa topologia real, não um cluster
distribuído hipotético.

---

## 0. Glossário — o que é cada peça

| Termo | O que é |
|---|---|
| **Broker** | Processo do Kafka que recebe, grava e entrega mensagens. Neste projeto, só existe 1. |
| **Tópico (topic)** | Categoria nomeada de mensagens (ex: `tickethigh.catalog.evento.criado`). Não guarda nada sozinho, é só o nome. |
| **Partição** | A fila real dentro do tópico — um log *append-only* (só se escreve no fim), com offsets próprios. Um tópico pode ter várias; este projeto usa 1. |
| **Offset** | Posição numérica de uma mensagem dentro de uma partição (0, 1, 2, ...), crescente. |
| **Producer** | Quem **escreve** mensagens no tópico. Neste projeto: `EventoProducer`, chamado por `EventoService.criarEvento()`. |
| **Consumer** | Quem **lê** mensagens do tópico. Neste projeto: `EventoConsumer`, anotado com `@KafkaListener`. |
| **Consumer Group** | Identificador (`group-id`) que agrupa consumers dividindo a leitura de um tópico entre si. Este projeto usa 1 grupo só: `ticket-catalog-group`. |
| **Controller** | O broker responsável por saber o estado do cluster (quem é líder de cada partição, quem está vivo). No modo KRaft, é um papel exercido pelo próprio broker, sem sistema externo (ZooKeeper). |
| **Serializer / Deserializer** | Conversão objeto Java ↔ bytes, na escrita (producer) e leitura (consumer), respectivamente. Ver seção 4 — este projeto usa um par assimétrico. |
| **`whenComplete`** | Callback assíncrono do `KafkaTemplate.send()`: roda depois que o broker confirma (ou falha), sem travar quem chamou `enviar()`. |

---

## 1. Componentes e onde vivem no código

```mermaid
flowchart LR
    Ctrl["EventoController"] --> Svc["EventoService.criarEvento()"]
    Svc -->|"1 save()"| PG[(Postgres)]
    Svc -->|"2 enviar(EVENTO_CRIADO, dto)"| Prod["EventoProducer"]
    Prod -->|"KafkaTemplate&lt;String,Object&gt;.send()"| Broker["Kafka Broker\n(node-id 1, broker+controller)"]
    Broker -->|"tópico tickethigh.catalog.evento.criado"| Cons["EventoConsumer\n(@KafkaListener, group=ticket-catalog-group)"]

    classDef cfg fill:#00000000,stroke-dasharray: 3 3
    KC["KafkaConfig.java\nProducerFactory / ConsumerFactory\n/ ListenerContainerFactory"]:::cfg -.configura.-> Prod
    KC -.configura.-> Cons
    KT["KafkaTopics.java\nEVENTO_CRIADO"]:::cfg -.constante.-> Svc
    KT -.constante.-> Cons
```

- `TipoIngressoService` **não** injeta `EventoProducer` — nenhuma operação de tipo de
  ingresso publica no Kafka hoje.
- `KafkaTestRunner` (`CommandLineRunner`) está **vazio** — não dispara mais nenhuma
  mensagem de teste no boot.
- Único ponto de publicação em todo o projeto: `EventoService.criarEvento()`.

---

## 2. Cluster: papel único do broker (KRaft, sem quorum disputado)

```mermaid
flowchart TB
    subgraph Node["Container kafka (node-id = 1)"]
        direction TB
        B["Papel: broker\n- líder de todas as partições\n- único ISR"]
        C["Papel: controller\n- só ele vota (quorum de 1)\n- sempre o controller ativo"]
    end
    B <-. mesmo processo .-> C
    Prod2["Producer"] -->|escreve| B
    Cons2["Consumer"] -->|lê| B
```

Não existe eleição de líder nem failover real: com `replication factor = 1`, se este
broker cair, a partição fica indisponível até ele voltar — não há réplica seguidora para
assumir.

---

## 3. Linha do tempo — `POST /eventos` até o consumer processar

```mermaid
sequenceDiagram
    participant Cliente
    participant Controller as EventoController
    participant Service as EventoService
    participant Postgres
    participant Producer as EventoProducer
    participant Broker as Kafka Broker (node-id=1, líder único)
    participant Consumer as EventoConsumer

    Cliente->>Controller: POST /eventos
    Controller->>Service: criarEvento(requestDTO)
    Service->>Postgres: save(evento)
    Postgres-->>Service: evento persistido (com ID)
    Service->>Service: eventoMapper.toResponseDTO()
    Service->>Producer: enviar(EVENTO_CRIADO, responseDTO)
    Producer->>Broker: kafkaTemplate.send() [não bloqueia]
    Service-->>Controller: retorna responseDTO
    Controller-->>Cliente: 201 Created (não espera o Kafka)

    par confirmação assíncrona do broker
        Broker-->>Broker: grava no fim do log (partição 0, offset N)
        Broker-->>Producer: ack
        Producer->>Producer: whenComplete → log "Confirmado pelo Broker!"
    and leitura pelo consumer group
        Consumer->>Broker: poll() [group ticket-catalog-group]
        Broker-->>Consumer: entrega offset N
        Consumer->>Consumer: log "FINALMENTE RECEBI"
    end
```

Ponto-chave: a resposta HTTP **não espera** a confirmação do broker nem o consumer —
`kafkaTemplate.send(...).whenComplete(...)` devolve o controle imediatamente; a
confirmação e o consumo acontecem depois, em threads separadas.

---

## 4. Serialização — assimetria entre producer e consumer

```mermaid
flowchart LR
    DTO["EventoResponseDTO (objeto Java)"] -->|"JacksonJsonSerializer"| JSON["bytes JSON\n(com metadado de tipo)"]
    JSON -->|"grava no log"| Topico["tickethigh.catalog.evento.criado"]
    Topico -->|"StringDeserializer"| Texto["String (JSON bruto, sem desserializar de volta pro DTO)"]
    Texto --> ConsumerMethod["EventoConsumer.consumir(Object mensagem)\napenas log.info(...)"]
```

| Lado | Key | Value | Efeito |
|---|---|---|---|
| Producer (`KafkaConfig.producerFactory`) | `StringSerializer` | `JacksonJsonSerializer` | Serializa o DTO como JSON completo |
| Consumer (`KafkaConfig.consumerFactory`) | `StringDeserializer` | `StringDeserializer` | Recebe o payload como **texto puro**, não reconstrói o DTO |

`consumir(Object mensagem)` aceita `Object` só porque `String` é um `Object` — não há
desserialização de volta para `EventoResponseDTO` no lado do consumer.

---

## 5. Configuração declarada

| Item | Valor | Arquivo |
|---|---|---|
| `bootstrap-servers` | `localhost:9092` (host) / `kafka:29092` (container) | `application.yml`, `docker-compose.yml` |
| `group-id` (consumer) | `ticket-catalog-group` | `KafkaConfig.java`, `EventoConsumer.java` |
| `auto-offset-reset` | `earliest` | `KafkaConfig.java` |
| Tópico | `tickethigh.catalog.evento.criado` | `KafkaTopics.EVENTO_CRIADO` |
| Partições do tópico | 1 (não configurado explicitamente → default do broker) | — |
| Replication factor | 1 | `docker-compose.yml` |
| `acks`, `enable.idempotence`, dead-letter, concorrência de listener | **não configurados** | comentados como TODO em `KafkaConfig.java` |

---

## 6. O que está conectado hoje vs. o que não está

| Fluxo | Status |
|---|---|
| `EventoService.criarEvento()` → Kafka | ✅ publica (`whenComplete`, não bloqueia) |
| `EventoService.removerEvento()` → Kafka | ❌ não publica |
| `TipoIngressoService` (adicionar/remover) → Kafka | ❌ não publica |
| `EventoConsumer` → reage à mensagem (ex: atualizar índice, notificar) | ❌ só loga |
| `KafkaTestRunner` → mensagem de teste no boot | ❌ removido, classe vazia |
| Tratamento de erro no consumer (dead-letter) | ❌ não configurado — exceção derruba o processamento da mensagem sem rastro |
| Consistência banco ↔ Kafka (Outbox) | ❌ não implementado — hoje `criarEvento()` grava nos dois sistemas sem garantia atômica. Ver [outbox.md](outbox.md) |
