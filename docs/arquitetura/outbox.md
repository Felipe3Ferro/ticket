# Outbox Pattern — Por que o `ticket-catalog` precisa dele

Estado: **decisão de arquitetura, ainda não implementada** (2026-10-19). Este documento
explica o *porquê*. O *como* (tabela, relay, código) será acrescentado conforme cada passo
for implementado.

O problema que motiva o Outbox está descrito em
[PROBLEMA_DUAL_WRITE.md](../problemas/PROBLEMA_DUAL_WRITE.md).

---

## 0. Glossário

| Termo | O que é |
|---|---|
| **Dual-write** | Gravar o mesmo fato em dois sistemas independentes (aqui: PostgreSQL e Kafka) sem uma transação que cubra os dois. |
| **Atomicidade** | "Ou faz tudo, ou não faz nada". O `@Transactional` garante isso **somente** para o PostgreSQL. |
| **Outbox** | Tabela no próprio PostgreSQL que guarda os eventos a publicar, gravados na **mesma transação** do dado de negócio. |
| **Relay** | Processo separado que lê a outbox, publica no Kafka e marca o registro como enviado. |
| **At-least-once** | Garantia de entrega "pelo menos uma vez": nunca perde, mas pode duplicar. |
| **Idempotência** | Processar a mesma mensagem uma ou várias vezes produz o mesmo resultado. |

---

## 1. O problema hoje

`EventoService.criarEvento()` grava em dois sistemas:

```java
@Transactional
public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) {
  Evento eventoSalvo = eventoRepository.save(evento);      // (A) PostgreSQL
  eventoProducer.enviar(KafkaTopics.EVENTO_CRIADO, dto);   // (B) Kafka
  return dto;
}                                                          // (C) COMMIT real do banco
```

O `save()` não confirma nada em (A): ele só deixa a gravação pendente dentro da transação.
O commit acontece em (C), **depois** de o Kafka já ter sido avisado em (B).

```mermaid
sequenceDiagram
    participant S as EventoService
    participant PG as PostgreSQL
    participant K as Kafka

    S->>PG: save(evento) [pendente na transação]
    S->>K: enviar(EVENTO_CRIADO)
    K-->>S: mensagem aceita
    S->>PG: COMMIT
    Note over PG: se o COMMIT falhar aqui, o Kafka<br/>já tem a mensagem e não dá para desfazer
```

### Cenários de falha

| Cenário | O que acontece | Consequência |
|---|---|---|
| **Evento fantasma** | O Kafka recebe a mensagem e o commit no banco falha. | Consumers reagem a um evento que **não existe** no banco. |
| **Evento perdido** | O commit funciona e a aplicação cai antes de o envio ao Kafka acontecer. | O banco tem o evento e o Kafka **nunca soube**, sem erro visível. |
| **Kafka indisponível** | O envio falha por timeout. | Ou a requisição falha à toa, ou o erro é engolido e o evento se perde. |

### Por que o `whenComplete` não resolve

O `whenComplete` só informa se o envio deu certo (útil para log e métrica). Ele não desfaz
o banco quando o envio falha, não impede o evento fantasma e não executa se a aplicação
cair antes do envio.

### Por que não usar transação distribuída (2PC)

- O Kafka não participa de XA/2PC como um banco relacional.
- Mantém locks nos dois sistemas e derruba a concorrência, que é o foco do projeto.
- O coordenador vira ponto único de falha.

---

## 2. A solução: Outbox

Em vez de gravar em dois sistemas, grava-se em **um só** e outro processo leva a
informação ao Kafka.

```mermaid
flowchart LR
    subgraph TX["Transação única no PostgreSQL"]
        E[("INSERT evento")]
        O[("INSERT outbox")]
    end
    Svc["EventoService"] --> TX
    TX -->|COMMIT atômico| PG[(PostgreSQL)]
    Relay["Relay (processo separado)"] -->|1. lê pendentes| PG
    Relay -->|2. publica| K["Kafka\nKafkaTopics.EVENTO_CRIADO"]
    Relay -->|3. marca como enviado| PG
```

A atomicidade do próprio PostgreSQL garante que o evento e a intenção de publicá-lo
**nascem juntos**: se um existe, o outro também. Os cenários "fantasma" e "perdido"
deixam de existir.

---

## 3. O custo: duplicatas

Se o relay publica no Kafka e cai **antes** de marcar o registro como enviado, ele
reenvia ao religar. A entrega passa a ser **at-least-once**: nunca perde, mas pode
duplicar.

A resposta é a **idempotência no consumer**: cada mensagem carrega um identificador
único; o consumer registra os IDs já processados e descarta os repetidos.

| Antes | Depois do Outbox |
|---|---|
| Pode **perder** ou **inventar** eventos | Nunca perde nem inventa |
| Sem duplicatas | Pode duplicar, tratado com idempotência |

---

## 4. Regras do projeto que o Outbox deve respeitar

Do `CLAUDE.md`:

- O tópico de destino continua vindo de `KafkaTopics`, nunca string literal.
- O payload do evento é **DTO serializado em JSON**, nunca entidade JPA.
- O serializer continua sendo `JacksonJsonSerializer`.
- A tabela é criada por migration Flyway (`db/migration/V{n}__{descricao}.sql`), em
  `snake_case`.
- O relay publica com `KafkaTemplate.send(...).whenComplete(...)` e só marca como enviado
  quando o broker confirmar.

> Atenção: o Outbox muda o fluxo padrão descrito na seção 6 do `CLAUDE.md` ("Kafka é
> publicado após persistência confirmada, dentro do service"). A publicação passa a ser
> feita pelo relay, fora do service. O `CLAUDE.md` deverá ser atualizado quando isso for
> implementado.

---

## 5. Próximos passos (roteiro de estudo)

1. Desenhar a tabela `outbox` e a migration.
2. Gravar na outbox dentro do `EventoService`, na mesma transação.
3. Criar o relay que publica no Kafka e marca como enviado.
4. Tornar o `EventoConsumer` idempotente.
5. Provar com Testcontainers (Postgres e Kafka reais).
