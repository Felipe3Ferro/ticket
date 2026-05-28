# 5. Idempotência

O capítulo 4 terminou com uma promessa incômoda: a entrega é *at-least-once*, então **a mesma
mensagem vai chegar mais de uma vez**. Aqui você vai forçar quatro mensagens antigas a serem
reentregues e ver o `ticket-orders` recusar todas sem errar.

Bancada: [`00-indice.md`](00-indice.md). **Este capítulo precisa do T2** (`make orders-dev`).

## O que eu quero entender
- O que é idempotência, de verdade?
- Como o consumer reconhece uma mensagem que já viu?
- Por que "registrar que já processei" na hora errada **perde** mensagens?

## A definição

> Uma operação é **idempotente** quando executá-la **uma vez ou várias vezes** produz o
> **mesmo resultado**.

| Operação | Idempotente? | Por quê |
|----------|--------------|---------|
| "Definir o saldo para R$ 100" | Sim | Repetir deixa em 100 |
| "Somar R$ 10 ao saldo" | **Não** | Cada repetição soma de novo |
| `DELETE /eventos/7` | Sim | Depois do primeiro, o evento já não existe |
| `POST /pedidos` | **Não** | Cada repetição cria outro pedido |

A ideia aqui: cada mensagem carrega um ID — o header `mensagem-id`, que você viu no capítulo
3 e descobriu no capítulo 4 ser o id do bilhete. O consumidor guarda os IDs que já processou
na tabela `mensagens_processadas`.

## Faça acontecer: a primeira passagem

Suba o pedidos no **T2** e crie um evento no T3. No **T2**:

```
INFO  EventoCriadoConsumer : Recebi a mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6
INFO  EventoService        : Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 processada: {"id": ...}
```

No **T3**, veja o registro e a posição do leitor:

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c \
  "select count(*) as ids_processados from mensagens_processadas;"
```

```
 ids_processados
-----------------
               4
```

## Faça acontecer: force a reentrega

Agora o laboratório. Você vai mandar o Kafka **reentregar tudo desde o começo** — é o que
aconteceria se o relay tivesse caído antes de marcar `enviado_em`.

1. No **T2**, `Ctrl+C` para parar o pedidos (o Kafka não deixa mexer no ponteiro de um grupo
   com leitor ativo).
2. No **T3**, devolva o ponteiro do grupo ao início:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --group ticket-orders-group \
  --topic tickethigh.catalog.evento.criado --reset-offsets --to-earliest --execute
```

```
GROUP                TOPIC                            PARTITION  NEW-OFFSET
ticket-orders-group  tickethigh.catalog.evento.criado 0          0
```

3. No **T2**, `make orders-dev` de novo. Observe:

```
Mensagem 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 já foi processada: descartando como duplicata
Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 já foi processada: descartando como duplicata
Mensagem dc6fbd9d-7129-452b-9d4f-56134f6c4799 já foi processada: descartando como duplicata
Mensagem ff9bedea-a3bf-4783-b70b-426dcfbcacef já foi processada: descartando como duplicata
```

4. No **T3**, confira que nada foi processado de novo:

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c \
  "select count(*) as ids_processados from mensagens_processadas;"
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group ticket-orders-group
```

```
 ids_processados
-----------------
               4          # → continua 4: nenhuma linha nova

TOPIC                            PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG
tickethigh.catalog.evento.criado 0         4              4              0
```

> **→ O que acabou de acontecer:** as **quatro** mensagens foram entregues de novo, o consumer
> **reconheceu todas** como repetidas, e a tabela continua com quatro linhas. O `LAG 0` diz
> que ele andou até o fim: as duplicatas foram descartadas **com sucesso**, não com erro —
> essa diferença é o ponto fino do próximo trecho.

## O código

```java
// ticket-orders/.../app/service/EventoService.java:22
@Transactional  // [caderno] registro do ID e processamento no MESMO "tudo ou nada"
public void processarEventoCriado(UUID idMensagem, String payload) {
  if (mensagemProcessadaRepository.registrarSeNova(idMensagem) == 0) {
    log.warn("Mensagem {} já foi processada: descartando como duplicata", idMensagem);
    return;   // [caderno] retornar SEM exceção = sucesso para o Kafka (o offset avança)
  }
  // ...processa; se lançar exceção, o rollback apaga o ID registrado acima
}
```

A decisão inteira é um número:

```java
// ticket-orders/.../domain/repository/MensagemProcessadaRepository.java:14
// Devolve 1 se o ID é novo e 0 se já existia. ON CONFLICT DO NOTHING evita a exceção de
// chave duplicada, que abortaria a transação inteira no PostgreSQL. MANDATORY: só faz
// sentido dentro da mesma transação do processamento.
@Modifying
@Transactional(propagation = Propagation.MANDATORY)
@Query(value = "INSERT INTO mensagens_processadas (id) VALUES (:id) ON CONFLICT (id) DO NOTHING",
       nativeQuery = true)
int registrarSeNova(@Param("id") UUID id);
```

```mermaid
flowchart TD
    A["Mensagem chega"] --> B["Abre transação"]
    B --> C{"registrarSeNova(id)"}
    C -->|"0: já existia"| D["Descarta como duplicata"] --> E["Commit: offset avança"]
    C -->|"1: inseriu"| F{"Processa"}
    F -->|ok| E
    F -->|erro| G["Rollback: o ID some"] --> H["Kafka reentrega"] --> A
```

## A versão ingênua, e por que ela perde mensagens

Analogia: um caixa que **carimba "PAGO" antes de pagar**. Se o sistema cair no meio, o
comprovante volta carimbado, é recusado como "já pago", e a conta nunca é paga.

```mermaid
sequenceDiagram
    participant K as Kafka
    participant C as Consumer
    participant DB as mensagens_processadas
    K->>C: mensagem X (1ª entrega)
    C->>DB: INSERT X (transação própria, confirma na hora)
    C->>C: processa... FALHA
    K->>C: mensagem X (retentativa)
    C->>DB: INSERT X → chave duplicada
    C->>C: "já vi": descarta
    Note over C,DB: X consta como processada,<br/>mas NUNCA foi processada
```

É o mesmo defeito do dual-write (evento perdido), agora do lado de quem consome. E
silencioso: a segunda entrega "dá certo" e esconde a falha da primeira. Por isso o
`@Transactional` do service e o `MANDATORY` do repositório: eles **obrigam** o registro do ID
e o processamento a dividirem o mesmo destino.

## As três armadilhas do caminho

| Armadilha | Por que quebra | Saída |
|-----------|----------------|-------|
| Capturar o erro de chave duplicada | No PostgreSQL, **um comando que falha aborta a transação inteira**; o commit seguinte também falha | `ON CONFLICT DO NOTHING` e olhar o retorno (1 ou 0) |
| Registrar com `save()` | Com ID preenchido, o `save` faz *merge* (UPDATE): a chave nunca recusa | `INSERT` explícito |
| Consumer acessando o repository | Mistura infraestrutura com regra e atrapalha a transação | O consumer só traduz; a transação fica no service |

**O que `@Modifying` faz:** avisa o Spring Data que a `@Query` **altera dados** e não é um
`select`. É ele que permite devolver `int` com as **linhas afetadas** — e esse número é a
decisão do consumer.

O consumer em si fica minúsculo, de propósito:

```java
// ticket-orders/.../infra/messaging/EventoCriadoConsumer.java:22
@KafkaListener(topics = KafkaTopics.EVENTO_CRIADO)
public void consumir(ConsumerRecord<String, String> mensagem) {
  UUID idMensagem = lerIdMensagem(mensagem);     // [caderno] só lê o header e o payload
  log.info("Recebi a mensagem {}", idMensagem);
  eventoService.processarEventoCriado(idMensagem, mensagem.value());
}
```

> `KafkaTopics` e `MensagemHeaders` do pedidos são **cópias** das do catálogo. Serviços não
> compartilham código: o contrato é duplicado e muda nos dois lados juntos (capítulo 1).

## Como provamos
| Prova | Tipo | O que mostra |
|-------|------|--------------|
| `EventoServiceTest` (orders), "registrar o ID e processar quando a mensagem é nova" | Unitário | Mensagem nova é registrada e processada |
| `EventoServiceTest` (orders), "descartar sem erro quando já foi processada" | Unitário | Duplicata não é reprocessada e **não lança exceção** |
| O laboratório deste capítulo | Manual, infra real | Quatro reentregas, zero reprocessamentos |

```bash
cd ticket-orders && ./gradlew test
```

**O que o teste unitário não prova:** que o **rollback apaga o ID** quando o processamento
falha. Isso depende da transação real do banco, e um mock não a tem. Hoje só o laboratório do
capítulo 6 mostra isso. Um teste de integração com Postgres real fecharia a lacuna.

## O que eu aprendi
1. Idempotente = repetir não muda o resultado; a entrega at-least-once **exige** isso.
2. Quem decide duplicata é um comando que devolve **1 ou 0**, não uma exceção.
3. Registrar "já processei" **fora** da transação do processamento perde mensagens.
4. Descartar duplicata é **sucesso**: retornar sem exceção faz o offset avançar.

## Para fixar
<details><summary>1. Por que capturar a exceção de chave duplicada não funciona no PostgreSQL?</summary>
Porque lá um comando que falha marca a transação inteira como abortada. Mesmo capturando a
exceção, o commit seguinte também falha.
</details>

<details><summary>2. O que o rollback faz pela idempotência?</summary>
Apaga o ID registrado quando o processamento falha. Assim a retentativa não é confundida com
duplicata e a mensagem é processada de verdade.
</details>

<details><summary>3. Por que o <code>LAG</code> ficou 0 depois de descartar quatro duplicatas?</summary>
Porque descartar sem exceção é sucesso para o Kafka: o offset avança normalmente. Se o
consumer lançasse erro, o Kafka reentregaria — que é o capítulo 6.
</details>

---
Anterior: [4. Dual-write e Outbox](04-dual-write-e-outbox.md) · Próximo:
[6. Falhas, retentativas e DLT](06-falhas-retentativas-e-dlt.md)
