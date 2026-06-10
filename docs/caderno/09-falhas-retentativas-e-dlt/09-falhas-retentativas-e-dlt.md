# Silent Failure (falha silenciosa)

*Capítulo 9 de 11 · 8 min de leitura · precisa do T1, T2 e T3, mais um T4 para ler a DLT*

A idempotência do capítulo 8 garantiu que repetir é seguro. Ela não disse **quantas vezes**
repetir, nem quanto esperar entre as tentativas, nem o que fazer com a mensagem que nunca vai
dar certo.

Liguei uma falha de propósito e cronometrei as entregas. Os intervalos vieram num padrão
limpo demais para ser acaso.

- - -

O comportamento padrão do Spring Kafka está resumido num comentário da nossa configuração:

```java
// ticket-orders/.../infra/config/KafkaErrorHandlerConfig.java:11
// Substitui o tratador padrão (10 tentativas sem espera e depois descarta a mensagem).
```

Dois defeitos nessa frase. **Sem espera**: as dez tentativas acontecem em milissegundos, então
se o erro for passageiro — um banco que oscilou por dois segundos — todas as dez falham antes
de ele se recuperar. É marteladas num sistema que já está mal. E **descarta no final**: a
mensagem é pulada e some. O evento se perde. Fica no log, mas se perde.

O `ticket-orders` tem uma chave de estudo para provocar isso:

```java
// ticket-orders/.../app/service/EventoService.java:15
// ⚠️ Chave de estudo: com true, o processamento falha de propósito.
private static final boolean SIMULAR_FALHA = false;
```

Parei o pedidos, troquei para `true`, subi de novo, e num quarto terminal deixei a DLT aberta
(este comando fica rodando; um aviso de tópico inexistente é normal, ele ainda vai nascer):

```bash
docker exec -it ticket-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado.DLT \
  --from-beginning --property print.headers=true
```

Criei um evento no T3 e fiquei olhando o T2 por uns quinze segundos:

```
11:10:31.545  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:32.634  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:34.724  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:38.771  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:46.864  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
```

Cinco entregas do mesmo id. Subtraindo os horários:

| De → para | Intervalo |
|-----------|-----------|
| 1ª → 2ª | 1,089 s |
| 2ª → 3ª | 2,090 s |
| 3ª → 4ª | 4,047 s |
| 4ª → 5ª | 8,093 s |

Um, dois, quatro, oito. Cada espera é o dobro da anterior, e isso não está em lugar nenhum do
código do consumer — está numa configuração de três linhas que ele nunca viu.

A ideia chama-se **backoff exponencial**: esperar um tempo que dobra a cada falha dá chance de
o problema passar, sem martelar um sistema que já está ruim. O primeiro intervalo cobre o blip
de rede; o último já cobre um restart.

A outra ideia é o **Dead Letter Topic**, a DLT: um tópico separado para onde vai a mensagem que
esgotou as tentativas. Ela para de travar a fila, mas não some — fica guardada, com o motivo,
esperando alguém investigar.

```mermaid
flowchart LR
    F["Fila principal<br/>evento.criado"] --> C["Consumer"]
    C -->|"ok"| OK[("mensagens_processadas")]
    C -->|"falhou 5x"| D["evento.criado.DLT<br/>(guardada, com o motivo)"]
    C -.->|"próxima mensagem<br/>segue normalmente"| F
```

As duas cabem no mesmo bean:

```java
// ticket-orders/.../infra/config/KafkaErrorHandlerConfig.java:16
private static final long INTERVALO_INICIAL_MS = 1000;
private static final double MULTIPLICADOR = 2.0;
private static final int RETENTATIVAS = 4;   // 1s, 2s, 4s, 8s → 1 tentativa + 4 = 5 entregas

// Partição negativa: o Kafka escolhe a partição da DLT. Repetir a partição original
// falharia se a DLT tivesse menos partições que o tópico original.
private static final int PARTICAO_ESCOLHIDA_PELO_KAFKA = -1;

@Bean
public DefaultErrorHandler errorHandler(KafkaTemplate<?, ?> kafkaTemplate) {
  var recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate, (mensagem, erro) ->
      new TopicPartition(KafkaTopics.EVENTO_CRIADO_DLT, PARTICAO_ESCOLHIDA_PELO_KAFKA));
  var backOff = new ExponentialBackOff(INTERVALO_INICIAL_MS, MULTIPLICADOR);
  backOff.setMaxAttempts(RETENTATIVAS);
  return new DefaultErrorHandler(recoverer, backOff);   // as esperas + o destino final
}
```

`RETENTATIVAS = 4` é o que explica as **cinco** linhas que eu contei: uma tentativa original
mais quatro retentativas. E o Spring Boot aplica esse bean a todos os `@KafkaListener`
automaticamente — o consumer não precisa saber que ele existe.

Vale reparar que a DLT é uma decisão de **quem consome**. O tópico é
`KafkaTopics.EVENTO_CRIADO_DLT`, declarado no pedidos, e não faz parte do contrato com o
catálogo. Quem produz não sabe nem precisa saber que ela existe.

## A mensagem na DLT conta a história inteira

No T4 ela chegou, e os headers são quase um relatório de incidente:

```
mensagem-id:d7e521ce-34e9-4194-86b1-d31860c9e07d,
kafka_dlt-exception-fqcn:org.springframework.kafka.listener.ListenerExecutionFailedException,
kafka_dlt-exception-cause-fqcn:java.lang.IllegalStateException,
kafka_dlt-exception-message:Listener method '...EventoCriadoConsumer.consumir(...)' threw
  exception; Falha simulada ao processar a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d,
kafka_dlt-exception-stacktrace:...
```

E as duas consultas que fecham o capítulo:

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c \
  "select count(*) as encontrado from mensagens_processadas
   where id='d7e521ce-34e9-4194-86b1-d31860c9e07d';"
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group ticket-orders-group
```

```
 encontrado
------------
          0        # o ID NÃO ficou registrado

CURRENT-OFFSET LOG-END-OFFSET LAG
5              5              0        # a fila não travou
```

Duas garantias de uma vez, e as duas vêm de capítulos anteriores.

O id **não** está em `mensagens_processadas` porque a cada tentativa o `@Transactional` do
capítulo 8 deu rollback e apagou o registro. É por isso que a segunda tentativa foi uma
tentativa de verdade, e não um "já vi isso, descarta". Sem aquele rollback, as retentativas
seriam teatro: a primeira falharia e as outras quatro descartariam a mensagem como duplicata.

E o `LAG 0` diz que a mensagem envenenada saiu da fila principal. Crie outro evento e veja: ele
também passa pelas cinco tentativas e vai para a DLT, mas o consumer segue vivo e lendo. Uma
mensagem que falha sempre — JSON quebrado, dado impossível — chama-se *poison message*, e sem
DLT ela ou trava a fila para sempre ou é descartada em silêncio. Foi isso que a `SIMULAR_FALHA`
fabricou.

## Reprocessar é decisão humana

A DLT só guarda. Nada a lê sozinho, e isso é de propósito: se algo reprocessasse
automaticamente, a mensagem voltaria a falhar e giraria para sempre.

Para reprocessar, parei os dois terminais, voltei `SIMULAR_FALHA = false`, devolvi o ponteiro
do grupo ao início (o mesmo comando do capítulo 8) e subi o pedidos de novo:

```
Mensagem 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 já foi processada: descartando como duplicata
Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 já foi processada: descartando como duplicata
Mensagem dc6fbd9d-7129-452b-9d4f-56134f6c4799 já foi processada: descartando como duplicata
Mensagem ff9bedea-a3bf-4783-b70b-426dcfbcacef já foi processada: descartando como duplicata
Mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d processada: {"id": "0b5644b9-...
```

As quatro que já tinham dado certo foram descartadas; **só a que havia falhado** foi
processada. Ninguém escolheu isso à mão, não há filtro nem lista de exceções: é a idempotência
do capítulo 8 decidindo pelo retorno 1 ou 0 do `registrarSeNova`. Reenviar o lote inteiro é
seguro porque o consumer já sabe se defender.

Ao terminar, confira que `SIMULAR_FALHA` voltou para `false`. Nunca comite com `true`.

- - -

Aqui a prova automatizada simplesmente **não existe**: nada testa o backoff nem a DLT. A
cronometragem que você leu acima foi feita à mão, lendo horários de log. Um teste de integração
poderia medir os intervalos e afirmar que a mensagem aparece na DLT depois da quinta tentativa,
e isso continua sendo uma lacuna.

Do que eu levo: tentar de novo sem esperar é ruído, e o backoff respeita a recuperação do outro
lado. Descartar no fim é perder o evento; a DLT transforma a perda em guarda, com o motivo
anexado. E a DLT não promete que a mensagem será processada algum dia — promete que ela não
some. Processar exige alguém corrigir a causa e reenviar, e aí a idempotência cuida de não
duplicar o que já tinha dado certo.

---
Anterior: [Duplicate Message (mensagem duplicada)](../08-idempotencia/08-idempotencia.md) · Próximo:
[Vendi 50 ingressos de um estoque de 10](../10-concorrencia-e-estoque/10-concorrencia-e-estoque.md)
