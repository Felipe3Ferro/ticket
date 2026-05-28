# 1. Ponto de partida

Dois serviços, dois bancos, e uma regra que explica quase todo problema dos capítulos
seguintes: **não existe transação entre dois sistemas independentes**. Aqui você vê os dois
bancos separados com os próprios olhos.

Monte a bancada antes de começar: [`00-indice.md`](00-indice.md), seção **A bancada**
(precisa do T1 e do T3).

## O que eu quero entender
- Por que o projeto tem `ticket-catalog` **e** `ticket-orders`, e não um programa só?
- O que significa, na prática, "cada serviço é dono do seu banco"?
- Por que o `ROLLBACK` do banco não desfaz o que já foi avisado a outro serviço?

## Faça acontecer: os dois bancos não se enxergam

A plataforma sobe **dois** PostgreSQL, em portas diferentes. No **T3**, pergunte a cada um
quais tabelas ele tem.

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c '\dt'
```

```
 Schema |         Name          | Type  | Owner
--------+-----------------------+-------+--------
 public | evento                | table | myuser
 public | flyway_schema_history | table | myuser
 public | outbox_eventos        | table | myuser
 public | tipo_ingresso         | table | myuser
```

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c '\dt'
```

```
 Schema |         Name          | Type  | Owner
--------+-----------------------+-------+--------
 public | flyway_schema_history | table | myuser
 public | mensagens_processadas | table | myuser
```

> **→ O que acabou de acontecer:** o `ordersdb` **não tem** a tabela `evento`. Não é
> permissão negada nem configuração faltando: a tabela não existe daquele lado. Se o
> `ticket-orders` quiser saber de um evento, não há `SELECT` possível — alguém precisa
> **contar** para ele. Esse "contar" é o Kafka, e é o capítulo 3.

Cada tabela nasceu do Flyway do seu próprio serviço:
[`ticket-catalog/.../db/migration/V1__init_schema.sql`](../../ticket-catalog/src/main/resources/db/migration/V1__init_schema.sql)
e
[`ticket-orders/.../db/migration/V1__create_mensagens_processadas.sql`](../../ticket-orders/src/main/resources/db/migration/V1__create_mensagens_processadas.sql).
Nenhum dos dois projetos conhece o script do outro.

## A plataforma em uma figura

```mermaid
flowchart LR
    U["Cliente HTTP"] --> CAT["ticket-catalog :8081<br/>eventos e ingressos"]
    CAT --> PG1[("ticketdb :5432")]
    CAT --> R[("Redis :6379")]
    CAT -. "aviso: evento criado" .-> K{{"Kafka :9092"}}
    K -. "mensagem" .-> ORD["ticket-orders :8082<br/>pedidos"]
    ORD --> PG2[("ordersdb :5433")]
```

- **Linha cheia**: chamada direta (HTTP, banco, cache) — quem chama espera a resposta.
- **Linha pontilhada**: comunicação **assíncrona** — quem envia não espera.
- O catálogo é dono de eventos e do estoque (`tipo_ingresso.quantidade_disponivel`); o
  pedidos é dono do que ele mesmo processou.

## Faça acontecer: a requisição atravessando o catálogo

Crie um evento (comando na bancada). A resposta é `201` com o corpo:

```json
{
  "id": "61d18cab-5722-4a24-8093-3189c3c1f0e8",
  "nome": "Show do Caderno",
  "dataHora": "2030-12-31T20:00:00",
  "local": "Estadio Teste",
  "tiposIngresso": [
    { "id": "59782065-...", "nomeSetor": "Pista", "preco": 100.0, "quantidadeDisponivel": 50 }
  ]
}
```

Agora mande um pedido **errado** de propósito: nome vazio e data no passado.

```bash
curl -s -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"","dataHora":"2020-01-01T20:00:00","local":""}'
```

```json
{
  "timestamp": "2026-12-03T11:13:00.687978",
  "status": 400,
  "message": "Erro de validação",
  "errors": [
    "dataHora: must be a date in the present or in the future",
    "nome: must not be blank"
  ]
}
```

E peça um id que não existe:

```bash
curl -s http://localhost:8081/api/v1/eventos/00000000-0000-0000-0000-000000000000
```

```json
{"timestamp":"2026-12-03T11:13:00.726337","status":404,
 "message":"Evento não encontrado com o ID: 00000000-0000-0000-0000-000000000000",
 "errors":null}
```

> **→ O que acabou de acontecer:** os três casos (201, 400, 404) saíram no **mesmo formato**.
> Os dois erros têm `timestamp`, `status`, `message` e `errors`, porque nenhum controller
> monta erro: quem monta é o `GlobalExceptionHandler`, sempre no record `ErroResponse`.

## O código

O caminho é sempre o mesmo. Abra os dois arquivos e compare com os `curl` acima:

```mermaid
flowchart LR
    A["Controller<br/>valida o DTO"] --> B["Service<br/>regra de negócio"]
    B --> C["Repository<br/>Spring Data JPA"]
    C --> D[("PostgreSQL")]
    B --> E["Mapper (MapStruct)<br/>Entity → ResponseDTO"]
```

```java
// ticket-catalog/.../app/controller/EventoController.java:26
@PostMapping
public ResponseEntity<EventoResponseDTO> criarEvento(
    @Valid @RequestBody EventoRequestDTO eventoRequestDTO) {   // [caderno] @Valid = o 400 acima
  EventoResponseDTO eventoCriado = eventoService.criarEvento(eventoRequestDTO);
  ...
}
```

O controller **não** tem regra de negócio, **não** trata erro e **não** conhece a entidade
JPA: entra e sai `record` de DTO.

| Peça | Arquivo | Papel |
|------|---------|-------|
| Controller | [`EventoController.java`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/controller/EventoController.java) | Valida o DTO e devolve HTTP |
| Service | [`EventoService.java`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/service/EventoService.java) | Transação, cache e regra |
| Erros | [`GlobalExceptionHandler.java`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/exception/GlobalExceptionHandler.java) | Converte exceção em `ErroResponse` |

## Por que isso tudo: a transação para na fronteira do serviço

**Transação** é um grupo de operações que valem **juntas ou não valem nenhuma**. O banco
garante isso com três comandos:

| Comando | O que faz |
|---------|-----------|
| `BEGIN` | Abre a transação; o que vier depois fica **pendente** |
| `COMMIT` | Confirma: tudo o que estava pendente passa a valer de uma vez |
| `ROLLBACK` | Desfaz: o pendente é descartado, como se nunca tivesse acontecido |

Funciona porque **um único sistema** controla todas as operações e pode desfazê-las. É o que
o `@Transactional` do Spring usa.

O problema aparece com **dois sistemas independentes** — e você acabou de ver que eles são
independentes mesmo, bancos diferentes em portas diferentes:

```mermaid
sequenceDiagram
    participant S as Serviço
    participant DB as Banco (tem transação)
    participant X as Outro sistema
    S->>DB: grava (pendente)
    S->>X: avisa
    X-->>S: recebeu (não dá para desfazer)
    S->>DB: COMMIT falha → ROLLBACK
    Note over DB,X: o banco desfez,<br/>o outro continua achando que aconteceu
```

O `ROLLBACK` só alcança o que o banco controla. O aviso que já saiu **não volta**. Esse é o
problema do capítulo 4, e lá você vai provocá-lo de propósito.

## As regras de convivência

| Regra | Por quê |
|-------|---------|
| Um banco por serviço (*database per service*) | Você acabou de ver: se o pedidos lesse o `ticketdb`, mudar uma tabela quebraria dois serviços |
| Serviços não compartilham código | Compartilhar biblioteca amarra versões e deploys |
| Contrato duplicado como constante (`KafkaTopics`, `MensagemHeaders`) | O contrato é o tópico, o header e o JSON; muda nos dois lados juntos |
| Comunicação só por Kafka | Acoplamento fraco (capítulo 3) |

## Como provamos
| Teste | Prova |
|-------|-------|
| `EventoControllerTest`, `TipoIngressoControllerTest` (`@WebMvcTest`) | Os 201, 204, 400 e 404 que você acabou de ver, **sem subir banco**, conferindo os campos do `ErroResponse` |
| `TicketApplicationTests` | O contexto do catálogo sobe e o `DataSource` conecta |
| `TicketOrdersApplicationTests` | O pedidos sobe e as migrations rodam no `ordersdb` |

```bash
make test-all
```

## O que eu aprendi
1. Dividir em serviços troca **simplicidade** por escala e independência.
2. "Banco por serviço" não é convenção: a tabela do outro **não existe** para você.
3. Uma transação vale **dentro de um sistema só**. Entre dois, não há `COMMIT` comum, e o
   `ROLLBACK` não desfaz o que o outro já recebeu.

## Para fixar
<details><summary>1. Por que o pedidos não pode dar <code>UPDATE</code> no estoque do catálogo?</summary>
Porque o estoque está no <code>ticketdb</code>, e no <code>ordersdb</code> a tabela
<code>tipo_ingresso</code> nem existe. O pedidos precisa <em>pedir</em> a reserva
(capítulo 7 e roteiro, etapa 3).
</details>

<details><summary>2. Por que o <code>ROLLBACK</code> não desfaz o aviso já enviado a outro serviço?</summary>
Porque ele só alcança o que o próprio banco controla. O outro é um sistema separado, que já
recebeu o aviso e não participa da transação.
</details>

<details><summary>3. Quem montou o JSON do erro 400?</summary>
O <code>GlobalExceptionHandler</code>, no record <code>ErroResponse</code>. O controller só
declarou <code>@Valid</code>.
</details>

---
Próximo: [2. Cache e leitura sob carga](02-cache-leitura-sob-carga.md) · Índice:
[00-indice.md](00-indice.md)
