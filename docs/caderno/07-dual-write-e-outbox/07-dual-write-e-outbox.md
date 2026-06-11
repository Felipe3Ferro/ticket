# Dual Write (gravação dupla)

*Capítulo 7 de 11 · 10 min de leitura · precisa do T1 e do T3*

Este é o capítulo que eu considero o mais importante do caderno, e o único em que a prova é
destrutiva: você vai derrubar o broker no meio do caminho e ver o sistema continuar correto.

O capítulo 6 parou num beco. O `whenComplete` avisa que o Kafka não recebeu a mensagem, mas
avisa **depois** do `COMMIT` do banco, quando já não há nada a fazer. Saber da falha sem poder
desfazê-la não é tratamento de erro; é só uma linha de log mais triste.

- - -

Criar um evento exige gravar no PostgreSQL **e** avisar o Kafka. São dois sistemas
independentes, como o capítulo 1 mostrou com `\dt`, e não existe um `COMMIT` que valha para os
dois. (Uma **transação** é um grupo de operações que valem juntas ou nenhuma: `BEGIN` abre e
deixa tudo pendente, `COMMIT` confirma de uma vez, `ROLLBACK` descarta. É o que o
`@Transactional` do Spring usa, e só vale dentro de **um** sistema.) A versão ingênua — que **não** é a que está no código deste projeto — seria:

```java
@Transactional
public EventoResponseDTO criarEvento(...) {
  eventoRepository.save(evento);          // (A) fica PENDENTE na transação
  eventoProducer.enviar(...);             // (B) o Kafka recebe, e isso NÃO se desfaz
  return dto;
}                                         // (C) o COMMIT real só acontece aqui
```

Isso tem dois defeitos, e eles são o mesmo defeito visto de dois ângulos.

O **evento perdido**: o Kafka está fora do ar, ou a aplicação morre entre o commit e o envio.
O dado existe no banco e ninguém jamais é avisado. O **evento fantasma**: a mensagem já saiu e
o commit falha depois. O mundo inteiro foi informado de um evento que não existe.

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

O reflexo é trocar a ordem das duas linhas. Não adianta: enviar antes do commit gera
fantasma, enviar depois gera perda. Você escolhe qual dos dois defeitos prefere, e é só isso
que a ordem te dá.

A saída é parar de gravar em dois lugares. Em vez de falar com o Kafka dentro da requisição, o
service grava um **bilhete** — "falta avisar o Kafka sobre isto" — numa tabela do próprio
banco, **na mesma transação** do evento. Outro processo, fora da requisição, lê os bilhetes e
publica.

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

Evento e bilhete vivem ou morrem juntos. Um rollback apaga o bilhete junto com o evento, e não
há fantasma. Um commit deixa o bilhete lá até a confirmação do broker, e não há perda. O
problema de "dois sistemas sem transação comum" virou "um sistema só, mais uma entrega
pendente".

## O bilhete, e a espera que ninguém vê

Criei um evento e olhei a tabela:

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, topico, criado_em, enviado_em from outbox_eventos order by criado_em desc limit 2;"
```

```
                  id                  |              topico              |         criado_em          |         enviado_em
--------------------------------------+----------------------------------+----------------------------+----------------------------
 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 | tickethigh.catalog.evento.criado | 11:03:29.234439 | 11:03:30.050951
```

O `criado_em` é do instante do `POST`. O `enviado_em` é de **0,8 segundo depois** — e o `201`
não esperou por isso em momento nenhum. O usuário foi embora antes.

E aquele `id` do bilhete é o `mensagem-id` que apareceu no header no capítulo 6. O id que
parecia aleatório ali tem origem aqui: ele não identifica o evento, identifica **a entrega**.

## Agora derrube o broker

Este é o teste de verdade:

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

Com o broker **desligado**. A mensagem de infraestrutura mais importante da plataforma fora do
ar, e a API nem percebeu. O bilhete conta o resto:

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, criado_em, enviado_em from outbox_eventos order by criado_em desc limit 1;"
```

```
                  id                  |         criado_em         |  enviado_em
--------------------------------------+---------------------------+--------------
 dc6fbd9d-7129-452b-9d4f-56134f6c4799 | 11:03:45.93226 |
                                                                   # vazio: PENDENTE
```

Nada foi perdido e nada foi inventado. O evento está no banco, o usuário tem seu `201`, e o
bilhete está ali com `enviado_em` vazio dizendo a verdade: o aviso não saiu **ainda**.

No T1, depois de um tempo, aparece a tentativa falhando:

```
WARN  OutboxRelay : Falha ao publicar o bilhete dc6fbd9d-...; será tentado no próximo ciclo
      org.apache.kafka.common.errors.TimeoutException:
      Topic tickethigh.catalog.evento.criado not present in metadata after 60000 ms.
```

E aqui apareceu um detalhe que eu só descobri porque rodei. Essa falha foi registrada às
**11:04:46** para um bilhete criado às **11:03:45** — um minuto depois, não dez segundos. Mas
o relay tem este limite:

```java
// ticket-catalog/.../infra/messaging/OutboxRelay.java:18
private static final long TIMEOUT_CONFIRMACAO_SEGUNDOS = 10;
```

Os 10 segundos limitam a espera **do ack**, depois que o `send()` já devolveu o futuro. Só que
com o broker fora o próprio `send()` trava antes disso, procurando os metadados do tópico — e
quem manda ali é o `max.block.ms` do produtor Kafka, **60 segundos por padrão**. Resultado:
cada ciclo do relay fica preso 60 s, não 1 s nem 10 s. É uma ponta solta real deste projeto: o
`@Scheduled(fixedDelay = 1000)` sugere um ritmo que, na falha, simplesmente não se cumpre.

## E agora traga o broker de volta

```bash
docker start ticket-kafka-1
```

Esperei um pouco e perguntei ao banco quanto cada bilhete tinha esperado:

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c \
  "select id, criado_em, enviado_em, (enviado_em - criado_em) as espera
   from outbox_eventos order by criado_em desc limit 3;"
```

```
                  id                  |         criado_em          |         enviado_em         |     espera
--------------------------------------+----------------------------+----------------------------+-----------------
 dc6fbd9d-7129-452b-9d4f-56134f6c4799 | 11:03:45.93226  | 11:05:13.403076 | 00:01:27.470816
 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 | 11:03:29.234439 | 11:03:30.050951 | 00:00:00.816512
 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 | 11:02:03.027954 | 11:02:03.559005 | 00:00:00.531051
```

O bilhete que atravessou a queda esperou **1 minuto e 27 segundos** e **foi publicado**. Os
outros dois, em condição normal, levaram 0,8 s e 0,5 s. Nenhum evento se perdeu durante a
queda, nenhum evento foi inventado, e a API nunca ficou indisponível.

Essa coluna `espera` é o resumo do capítulo inteiro. É isso que a Outbox compra.

## As duas peças, e os detalhes que são a garantia

```java
// ticket-catalog/.../infra/messaging/OutboxPublisher.java:20
@Transactional(propagation = Propagation.MANDATORY)  // exige transação já aberta
public void registrar(String topico, Object mensagem) {
  OutboxEvento bilhete = OutboxEvento.builder()
      .topico(topico)
      .payload(objectMapper.writeValueAsString(mensagem))  // serializa UMA vez, aqui
      .build();
  outboxEventoRepository.save(bilhete);
}
```

O `MANDATORY` é uma trava de segurança contra o futuro. Chamar `registrar` **fora** de uma
transação dá erro em vez de gravar um bilhete sem garantia nenhuma. É o que impede alguém —
daqui a seis meses, com pressa — de desfazer o padrão sem perceber que desfez.

```java
// ticket-catalog/.../infra/messaging/OutboxRelay.java:25
@Scheduled(fixedDelay = INTERVALO_MS)              // 1 s após o fim do ciclo anterior
public void publicarPendentes() {
  List<OutboxEvento> pendentes = outboxEventoRepository
      .findByEnviadoEmIsNullOrderByCriadoEmAsc(PageRequest.ofSize(TAMANHO_LOTE));
  for (OutboxEvento bilhete : pendentes) {
    if (!tentarPublicar(bilhete)) break;           // falhou: para, para preservar a ORDEM
  }
}
// tentarPublicar: enviar(...).get(10, SECONDS)    // espera o ack do broker
//                 bilhete.marcarComoEnviado()     // só DEPOIS da confirmação
```

Quatro detalhes pequenos carregam a garantia inteira. O `.get(timeout)` **bloqueia de
propósito** — o relay roda em segundo plano, então esperar o broker não atrasa requisição
nenhuma; é o lugar certo para ser lento. O `enviado_em` só é gravado após o ack, de modo que
se o relay cair antes disso o bilhete continua pendente e será reenviado. O `break` no
primeiro erro preserva a **ordem**: não publica o segundo se o primeiro falhou. E um índice
parcial `where enviado_em is null` (no `V3__create_outbox_eventos.sql`) impede que a consulta
de pendentes varra a tabela inteira conforme ela cresce.

A tabela em si é modesta: `id`, `topico`, `payload` em JSONB, `criado_em`, `enviado_em`. Quem
grava bilhete é **todo** service que muda recurso-chave — `EventoService` ao criar e remover,
`TipoIngressoService` ao adicionar e remover — cada um no seu tópico do capítulo 6. Nenhum
deles fala com o Kafka.

## E a Outbox cria o próximo problema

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

A mensagem foi entregue, o ack voltou, e o relay morreu no meio centímetro entre receber o ack
e gravar `enviado_em`. Quando ele voltar, o bilhete ainda está pendente, e ele vai publicar de
novo.

Isso é **at-least-once**: entrega pelo menos uma vez. Nunca perde, pode repetir. E não é
descuido — é o preço inevitável de escolher "não perder" quando os dois lados não têm commit
comum. A solução de um problema fabricou o próximo, que é o capítulo 8.

- - -

A prova automatizada aqui é mais magra do que eu gostaria. O `EventoServiceTest` garante que
`criarEvento` grava o evento **e** chama `OutboxPublisher.registrar`, e que o service não fala
com o Kafka. O `EventoProducerTest` garante que um envio falho produz um futuro falho, que é
o que impede o relay de marcar o bilhete como enviado.

Mas **`OutboxPublisher` e `OutboxRelay` não têm teste nenhum**. Nada automatizado prova o
`MANDATORY`, nem a ordem de envio, nem o `break` no primeiro erro, nem que `enviado_em` só é
gravado após o ack. Tudo isso que você acabou de ler como garantia está, hoje, provado apenas
pelo laboratório deste capítulo, feito à mão.

Três coisas eu levo daqui. Sem commit em comum, escolher uma ordem só troca um defeito por
outro — não existe ordem boa. A Outbox transforma "gravar em dois lugares" em "gravar em um
lugar e entregar depois", que é um problema que a gente sabe resolver. E garantia forte custa
duplicata, sempre; quem consome é que vai pagar essa conta.

---
Visual: [visual.html](visual.html) · Anterior: [O tópico que ninguém lê](../06-mensageria-e-kafka/06-mensageria-e-kafka.md) · Próximo:
[Duplicate Message (mensagem duplicada)](../08-idempotencia/08-idempotencia.md)
