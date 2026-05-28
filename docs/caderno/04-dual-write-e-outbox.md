# 4. Dual-write e Outbox

O capítulo mais importante da mensageria. O capítulo 3 terminou num beco: o `whenComplete`
informa a falha do Kafka mas não desfaz o `COMMIT` do banco. Aqui você vai **derrubar o
Kafka de propósito** e ver o sistema continuar correto.

Bancada: [`00-indice.md`](00-indice.md) (T1 e T3).

## O que eu quero entender
- Por que "salvar e depois publicar" parece certo e não é?
- Como a Outbox resolve isso sem transação distribuída?
- Qual o preço da solução?

## O problema: duas gravações, nenhum commit em comum

Criar um evento exige gravar no PostgreSQL **e** avisar o Kafka. São dois sistemas
independentes (capítulo 1), e não existe um `COMMIT` que valha para os dois. A versão
ingênua, que **não** é o que está no código:

```java
@Transactional
public EventoResponseDTO criarEvento(...) {
  eventoRepository.save(evento);          // (A) fica PENDENTE na transação
  eventoProducer.enviar(...);             // (B) o Kafka recebe, e isso NÃO se desfaz
  return dto;
}                                         // (C) o COMMIT real só acontece aqui
```

### Os dois defeitos (dois lados da mesma moeda)

| | Banco | Kafka | Causa |
|---|---|---|---|
| **Evento perdido** | tem | não tem | Kafka cai, ou a aplicação cai entre o commit e o envio |
| **Evento fantasma** | não tem | tem | O commit falha **depois** de a mensagem já ter ido |

```mermaid
sequenceDiagram
    participant S as Service
    participant PG as PostgreSQL
    participant K as Kafka
    Note over S,K: Evento fantasma
    S->>PG: save (pendente)
    S->>K: enviar ✔ (irreversível)
    S->>PG: COMMIT ✘ (falha, rollback)
    Note over PG,K: o banco desfez, o Kafka não
```

**Trocar a ordem não resolve:** enviar *antes* do commit gera fantasma; *depois* gera perda.
E `try/catch` ou `whenComplete` só **informam**.

## A ideia: gravar em um sistema só

Em vez de falar com o Kafka dentro da requisição, grava-se um **bilhete** ("falta avisar o
Kafka sobre isto") numa tabela **do próprio banco, na mesma transação** do evento. Outro
processo lê os bilhetes e publica.

```mermaid
flowchart LR
    subgraph TX["Uma transação (tudo ou nada)"]
        E["INSERT evento"]
        B["INSERT bilhete<br/>em outbox_eventos"]
    end
    TX --> PG[("ticketdb")]
    R["OutboxRelay<br/>a cada 1 s"] -->|"1. lê pendentes"| PG
    R -->|"2. publica e espera o ack"| K{{"Kafka"}}
    R -->|"3. marca enviado_em"| PG
```

Commit e bilhete **vivem ou morrem juntos**: rollback apaga o bilhete (sem fantasma), e o
bilhete fica lá até a confirmação (sem perda).

## Faça acontecer: o bilhete e a espera

No **T3**, crie um evento e olhe a tabela de bilhetes:

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, topico, criado_em, enviado_em from outbox_eventos order by criado_em desc limit 2;"
```

```
                  id                  |              topico              |         criado_em          |         enviado_em
--------------------------------------+----------------------------------+----------------------------+----------------------------
 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 | tickethigh.catalog.evento.criado | 2026-12-03 11:03:29.234439 | 2026-12-03 11:03:30.050951
```

> **→ O que acabou de acontecer:** o `criado_em` é de quando você chamou o `POST`; o
> `enviado_em`, de **0,8 segundo depois**. O `201` não esperou por isso. E esse `id` do
> bilhete é o `mensagem-id` que você viu no header no capítulo 3 — agora você sabe de onde
> ele vem.

## Faça acontecer: derrube o Kafka

Agora o teste de verdade. No **T3**:

```bash
docker stop ticket-kafka-1
curl -s -w "\nHTTP %{http_code}\n" -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"Evento sem Kafka","dataHora":"2030-12-31T20:00:00","local":"Estadio Teste",
       "tiposIngresso":[{"nomeSetor":"Pista","preco":100.00,"quantidadeDisponivel":10}]}'
```

```
HTTP 201
```

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, criado_em, enviado_em from outbox_eventos order by criado_em desc limit 1;"
```

```
                  id                  |         criado_em         |  enviado_em
--------------------------------------+---------------------------+--------------
 dc6fbd9d-7129-452b-9d4f-56134f6c4799 | 2026-12-03 11:03:45.93226 |
                                                                   # → vazio: PENDENTE
```

> **→ O que acabou de acontecer:** com o **broker desligado**, o usuário recebeu `201` e o
> evento está no banco. Nada foi perdido e nada foi inventado: o bilhete existe, com
> `enviado_em` vazio. O aviso não saiu — **ainda**.

Olhe o **T1**. Depois de um tempo aparece:

```
WARN  OutboxRelay : Falha ao publicar o bilhete dc6fbd9d-...; será tentado no próximo ciclo
      org.apache.kafka.common.errors.TimeoutException:
      Topic tickethigh.catalog.evento.criado not present in metadata after 60000 ms.
```

### Um detalhe que só aparece rodando

A falha acima foi registrada às **11:04:46** para um bilhete criado às **11:03:45** — um
minuto depois, não 10 segundos. Mas o relay tem este limite:

```java
// ticket-catalog/.../infra/messaging/OutboxRelay.java:18
private static final long TIMEOUT_CONFIRMACAO_SEGUNDOS = 10;
```

Os 10 segundos limitam a espera **do ack**, depois que `send()` devolveu o futuro. Só que,
com o broker fora, o próprio `send()` trava antes disso buscando os metadados do tópico — e
quem manda ali é o `max.block.ms` do produtor Kafka, **60 segundos por padrão**. Resultado:
cada ciclo do relay fica preso 60 s, não 1 s nem 10 s. É uma ponta solta real: o
`@Scheduled(fixedDelay = 1000)` sugere um ritmo que, na falha, não se cumpre.

## Faça acontecer: traga o Kafka de volta

```bash
docker start ticket-kafka-1
```

Espere e consulte de novo, agora pedindo a diferença:

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, criado_em, enviado_em, (enviado_em - criado_em) as espera
   from outbox_eventos order by criado_em desc limit 3;"
```

```
                  id                  |         criado_em          |         enviado_em         |     espera
--------------------------------------+----------------------------+----------------------------+-----------------
 dc6fbd9d-7129-452b-9d4f-56134f6c4799 | 2026-12-03 11:03:45.93226  | 2026-12-03 11:05:13.403076 | 00:01:27.470816
 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 | 2026-12-03 11:03:29.234439 | 2026-12-03 11:03:30.050951 | 00:00:00.816512
 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 | 2026-12-03 11:02:03.027954 | 2026-12-03 11:02:03.559005 | 00:00:00.531051
```

> **→ O que acabou de acontecer:** o bilhete que esperou o Kafka voltar levou **1 min 27 s** e
> **foi publicado**. Os outros, em condição normal, levaram **0,8 s** e **0,5 s**. Nenhum
> evento se perdeu durante a queda, e a API nunca ficou indisponível. É isso que a Outbox
> compra.

## O código: duas peças

```java
// ticket-catalog/.../infra/messaging/OutboxPublisher.java:20
@Transactional(propagation = Propagation.MANDATORY)  // [caderno] exige transação já aberta
public void registrar(String topico, Object mensagem) {
  OutboxEvento bilhete = OutboxEvento.builder()
      .topico(topico)
      .payload(objectMapper.writeValueAsString(mensagem))  // [caderno] serializa UMA vez, aqui
      .build();
  outboxEventoRepository.save(bilhete);
}
```

`MANDATORY` é a trava de segurança: chamar `registrar` **fora** de uma transação dá erro, em
vez de gravar um bilhete sem garantia. É o que impede alguém de desfazer o padrão sem
perceber.

```java
// ticket-catalog/.../infra/messaging/OutboxRelay.java:25
@Scheduled(fixedDelay = INTERVALO_MS)              // [caderno] 1 s após o fim do ciclo anterior
public void publicarPendentes() {
  List<OutboxEvento> pendentes = outboxEventoRepository
      .findByEnviadoEmIsNullOrderByCriadoEmAsc(PageRequest.ofSize(TAMANHO_LOTE));
  for (OutboxEvento bilhete : pendentes) {
    if (!tentarPublicar(bilhete)) break;           // [caderno] falhou: para, para preservar a ORDEM
  }
}
// tentarPublicar: enviar(...).get(10, SECONDS)    // [caderno] espera o ack do broker
//                 bilhete.marcarComoEnviado()     // [caderno] só DEPOIS da confirmação
```

Detalhes pequenos que são a garantia inteira:

| Detalhe | Por que importa |
|---------|-----------------|
| `.get(timeout)` **bloqueia de propósito** | O relay roda em segundo plano; esperar o broker não atrasa nenhuma requisição HTTP |
| `enviado_em` só após o ack | Se o relay cair antes, o bilhete continua pendente e será reenviado |
| `break` no primeiro erro | Preserva a **ordem**: não publica o 2º se o 1º falhou |
| Índice parcial `where enviado_em is null` | A consulta de pendentes não varre a tabela toda (`V3__create_outbox_eventos.sql`) |

A tabela é simples: `id`, `topico`, `payload` (JSONB), `criado_em`, `enviado_em`. Quem grava
bilhete é **todo** service que muda recurso-chave — `EventoService` (criar e remover) e
`TipoIngressoService` (adicionar e remover) —, cada um no tópico correspondente do capítulo 3.
O service **nunca** chama o Kafka.

## O preço: pode duplicar

```mermaid
sequenceDiagram
    participant R as Relay
    participant K as Kafka
    participant PG as Banco
    R->>K: publica bilhete X
    K-->>R: ack
    Note over R: o relay cai aqui
    R-xPG: marcar enviado_em (não aconteceu)
    Note over R,PG: ao voltar, X ainda está pendente: é publicado DE NOVO
```

Isso é **at-least-once** (entrega "pelo menos uma vez"): nunca perde, mas pode repetir. A
solução de um problema criou o próximo.

## Como provamos
| Teste | Prova |
|-------|-------|
| `EventoServiceTest`, "salvar o evento e registrar o bilhete na outbox" | `criarEvento` grava o evento **e** chama `OutboxPublisher.registrar`; o service não fala com o Kafka |
| `EventoProducerTest` | Se o envio falha, o futuro falha — é isso que impede o relay de marcar o bilhete como enviado |

**Lacuna: `OutboxPublisher` e `OutboxRelay` não têm teste.** Nada automatizado prova o
`MANDATORY`, a ordem de envio, o `break` no primeiro erro nem o `enviado_em` só após o ack.
A prova hoje é o laboratório deste capítulo, à mão.

## O que eu aprendi
1. Sem commit em comum, escolher uma ordem só troca um defeito por outro.
2. A Outbox transforma "gravar em dois lugares" em "gravar em um lugar + entregar depois".
3. Com o broker fora do ar a API **continua respondendo 201**, e nada se perde.
4. Garantia forte (não perder) custa **duplicata**, e quem consome precisa lidar com ela.

## Para fixar
<details><summary>1. Por que o evento e o bilhete precisam estar na mesma transação?</summary>
Para existirem os dois ou nenhum. Em rollback o bilhete some junto (sem fantasma); em
sucesso o bilhete garante que o aviso vai sair (sem perda).
</details>

<details><summary>2. O que acontece se o Kafka ficar fora do ar por uma hora?</summary>
Os bilhetes se acumulam com <code>enviado_em</code> vazio e saem, em ordem, quando ele
voltar — você viu a versão de 1 minuto e meio disso. A criação de eventos nunca para.
</details>

<details><summary>3. Por que o relay esperou 60 s, e não os 10 s configurados?</summary>
Porque os 10 s limitam a espera do <em>ack</em>. Com o broker fora, o próprio
<code>send()</code> trava buscando metadados, limitado pelo <code>max.block.ms</code> do
produtor (60 s por padrão).
</details>

---
Anterior: [3. Mensageria](03-mensageria-e-kafka.md) · Próximo:
[5. Idempotência](05-idempotencia.md)
