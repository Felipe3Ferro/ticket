# Problema: Dual-write (gravar em dois sistemas sem transação em comum)

Estado: **resolvido com o Outbox Pattern** (2026-10-21). A solução está em
[../arquitetura/ticket-catalog/outbox.md](../arquitetura/ticket-catalog/outbox.md).

---

## 1. O problema em uma frase

Quando um fato precisa ser registrado em **dois sistemas independentes**, não existe um
"commit" único que valha para os dois. Um pode confirmar e o outro falhar, e os dois
passam a discordar sobre o que aconteceu.

## 2. Analogia

Uma loja anota a venda no caderno e depois liga para o entregador. Se o telefone cai,
a venda existe, mas a entrega nunca acontece, e ninguém percebe.

## 3. Onde acontece no `ticket-catalog`

`EventoService.criarEvento()` grava no PostgreSQL e avisa o Kafka:

```java
@Transactional
public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) {
  Evento eventoSalvo = eventoRepository.save(evento);      // (A) PostgreSQL
  eventoProducer.enviar(KafkaTopics.EVENTO_CRIADO, dto);   // (B) Kafka
  return dto;
}                                                          // (C) COMMIT real do banco
```

O `save()` não confirma nada em (A): só deixa a gravação pendente dentro da transação.
O commit acontece em (C), **depois** de o Kafka já ter sido avisado em (B).

O `@Transactional` é atômico apenas para o PostgreSQL. O Kafka está fora do alcance do
Spring, e uma mensagem que já chegou a ele **não pode ser desfeita**.

## 4. Os dois problemas

São os dois lados da mesma moeda: o banco e o Kafka passam a discordar.

| | Banco | Kafka |
|---|---|---|
| **Evento perdido** | tem o evento | não recebeu |
| **Evento fantasma** | não tem o evento | recebeu |

### 4.1 Evento perdido (banco sim, Kafka não)

O evento foi salvo, mas o Kafka nunca soube dele.

Causas possíveis:
- O Kafka cai ou fica indisponível na hora do envio.
- A aplicação cai depois do commit e antes de o envio acontecer.
- O envio falha e o erro é apenas registrado em log.

Por que o código não percebe: o `kafkaTemplate.send(...)` é **assíncrono**. Ele entrega a
mensagem a uma fila interna e devolve o controle na hora, sem lançar exceção. O
`EventoProducer` só escreve `log.error` dentro do `whenComplete`, que roda depois que o
método `enviar` já terminou. Como nada é lançado, o `@Transactional` não desfaz o `save`.

```mermaid
sequenceDiagram
    participant S as EventoService
    participant PG as PostgreSQL
    participant K as Kafka (fora do ar)
    participant U as Usuário

    S->>PG: save(evento) [pendente]
    S->>K: enviar() [assíncrono, não lança erro]
    S->>PG: COMMIT (sucesso)
    S-->>U: 201 Created
    K--xS: whenComplete: falhou (só log.error)
    Note over PG,K: o banco tem o evento, o Kafka nunca soube<br/>e ninguém foi avisado
```

Consequência: serviços que dependem do aviso nunca reagem. O evento existe no catálogo,
mas é invisível para o resto do sistema, **sem nenhum erro visível** para quem usa.

### 4.2 Evento fantasma (Kafka sim, banco não)

O Kafka recebeu a mensagem, mas o evento não existe no banco.

O motivo está na ordem real do código: o commit vem **por último**.

1. `save()` fica pendente na transação.
2. `enviar()` entrega a mensagem ao Kafka.
3. O método termina e só então acontece o **commit**.

Se o commit falha (constraint violada, queda de conexão com o banco, rollback), o banco
desfaz o evento, mas a mensagem já está no Kafka.

```mermaid
sequenceDiagram
    participant S as EventoService
    participant PG as PostgreSQL
    participant K as Kafka
    participant C as Consumers

    S->>PG: save(evento) [pendente]
    S->>K: enviar()
    K-->>C: entrega a mensagem
    S->>PG: COMMIT (falha, rollback)
    Note over PG,K: o banco desfez o evento,<br/>o Kafka continua com a mensagem
```

Por que é pior que o evento perdido: **uma mensagem já entregue não pode ser desfeita**. O
`@Transactional` só reverte o que o Spring controla (o PostgreSQL). Os consumers reagem a
algo que nunca existiu, como um serviço de notificação avisando "Show X criado!" para um
show que não está no banco.

### 4.3 Trocar a ordem não resolve

Só troca um defeito pelo outro:
- Enviar **antes** do commit gera evento fantasma.
- Enviar **depois** do commit gera evento perdido.

## 5. O que NÃO resolve

- **`whenComplete`**: só informa se o envio deu certo. Não desfaz o banco, não impede o
  evento fantasma e nem executa se a aplicação cair antes do envio.
- **`try/catch` em volta do envio**: não é executado se a aplicação cai, e engolir o erro
  esconde a perda.
- **Transação distribuída (2PC)**: o Kafka não participa dela como um banco, ela mantém
  locks nos dois sistemas (derruba a concorrência) e o coordenador vira ponto único de
  falha.

## 6. A direção da solução

Gravar em **um sistema só**: o evento e um "bilhete" (`avisar o Kafka`) entram no
PostgreSQL na mesma transação. Outro processo lê os bilhetes e publica no Kafka. O custo
é aceitar **duplicatas** (at-least-once), tratadas com idempotência no consumer.
Detalhes em [../arquitetura/ticket-catalog/outbox.md](../arquitetura/ticket-catalog/outbox.md).
