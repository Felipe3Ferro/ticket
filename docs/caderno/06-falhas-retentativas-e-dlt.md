# 6. Falhas, retentativas e DLT

A idempotência garante que repetir é seguro. Falta decidir **quantas vezes** repetir,
**esperando quanto**, e para onde vai a mensagem que nunca dá certo. Aqui você vai ligar uma
falha de propósito e cronometrar as tentativas.

Bancada: [`00-indice.md`](00-indice.md), com T1, T2 e T3. Você também vai usar um **T4** para
ler a DLT.

## O que eu quero entender
- O que o Spring Kafka faz por padrão quando o consumer lança erro?
- O que é backoff e por que esperar entre as tentativas?
- Para onde vai a mensagem que nunca é processada?

## O comportamento padrão e por que ele não serve

O comentário da configuração resume o padrão do Spring Kafka:

```java
// ticket-orders/.../infra/config/KafkaErrorHandlerConfig.java:11
// Substitui o tratador padrão (10 tentativas sem espera e depois descarta a mensagem).
```

Dois defeitos:
1. **Sem espera:** as 10 tentativas acontecem em milissegundos. Se o erro é passageiro (um
   banco que oscilou), todas falham antes de ele se recuperar.
2. **Descarta no final:** a mensagem é **pulada** e some. O evento se perde — de forma
   visível no log, mas se perde.

## Faça acontecer: ligue a falha

O `ticket-orders` tem uma chave de estudo para isso:

```java
// ticket-orders/.../app/service/EventoService.java:15
// ⚠️ Chave de estudo: com true, o processamento falha de propósito.
private static final boolean SIMULAR_FALHA = false;
```

1. No **T2**, `Ctrl+C`.
2. Troque para `SIMULAR_FALHA = true` e salve.
3. No **T2**, `make orders-dev`.
4. No **T4**, deixe a DLT aberta (este comando **fica rodando**; um aviso de tópico
   inexistente é normal, ele ainda vai nascer):

```bash
docker exec -it ticket-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado.DLT \
  --from-beginning --property print.headers=true
```

5. No **T3**, crie um evento e olhe o **T2** por uns 15 segundos.

```
11:10:31.545  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:32.634  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:34.724  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:38.771  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
11:10:46.864  Recebi a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d
```

> **→ O que acabou de acontecer:** cinco entregas do **mesmo** id. Agora subtraia os horários:
>
> | De → para | Intervalo |
> |-----------|-----------|
> | 1ª → 2ª | 1,089 s |
> | 2ª → 3ª | 2,090 s |
> | 3ª → 4ª | 4,047 s |
> | 4ª → 5ª | 8,093 s |
>
> **1, 2, 4, 8**: cada espera é o dobro da anterior. Isso é **backoff exponencial**, e não
> está no código do consumer — está numa configuração de três linhas.

## As duas ideias

**Backoff exponencial.** Esperar um tempo que **dobra** a cada falha dá chance de o problema
passar, sem martelar um sistema que já está ruim.

**Dead Letter Topic (DLT).** Um tópico para onde vai a mensagem que **esgotou as tentativas**.
Ela deixa de travar a fila, mas fica guardada para alguém investigar.

```mermaid
flowchart LR
    F["Fila principal<br/>evento.criado"] --> C["Consumer"]
    C -->|"ok"| OK[("mensagens_processadas")]
    C -->|"falhou 5x"| D["evento.criado.DLT<br/>(guardada, com o motivo)"]
    C -.->|"próxima mensagem<br/>segue normalmente"| F
```

## O código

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
  return new DefaultErrorHandler(recoverer, backOff);   // [caderno] as esperas + o destino final
}
```

`RETENTATIVAS = 4` explica as **5** linhas que você contou: 1 tentativa original + 4
retentativas. E um detalhe que dispensa código:

```java
// O Spring Boot aplica este bean a todos os @KafkaListener automaticamente.
```

A DLT é uma decisão de **quem consome**: ela é do pedidos (`KafkaTopics.EVENTO_CRIADO_DLT`) e
não faz parte do contrato com o catálogo.

## Faça acontecer: a mensagem na DLT

Olhe o **T4**. A mensagem chegou, e os headers contam a história inteira:

```
mensagem-id:d7e521ce-34e9-4194-86b1-d31860c9e07d,
kafka_dlt-exception-fqcn:org.springframework.kafka.listener.ListenerExecutionFailedException,
kafka_dlt-exception-cause-fqcn:java.lang.IllegalStateException,
kafka_dlt-exception-message:Listener method '...EventoCriadoConsumer.consumir(...)' threw
  exception; Falha simulada ao processar a mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d,
kafka_dlt-exception-stacktrace:...
```

No **T3**, as duas confirmações que importam:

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
          0        # → o ID NÃO ficou registrado

CURRENT-OFFSET LOG-END-OFFSET LAG
5              5              0        # → a fila não travou
```

> **→ O que acabou de acontecer:** duas garantias, de uma vez.
> - O id **não** está em `mensagens_processadas`: a cada tentativa o `@Transactional` do
>   capítulo 5 deu rollback e apagou o registro. É por isso que a 2ª tentativa foi uma
>   tentativa de verdade, e não um "já vi isso".
> - `LAG 0`: a mensagem envenenada saiu da fila principal. Crie **outro** evento e veja: ele
>   também passa pelas 5 tentativas e vai à DLT, mas o consumer segue vivo e lendo.

## Mensagem envenenada (*poison message*)

Uma mensagem que falha **sempre** — um JSON quebrado, um dado impossível — é uma *poison
message*. Sem a DLT ela trava a fila ou se perde; com a DLT ela é isolada e as seguintes
continuam passando. Foi o que a `SIMULAR_FALHA` fabricou.

## Faça acontecer: reprocessar depois de corrigir

A DLT só **guarda**; nada a lê sozinho. Reprocessar é decisão humana.

1. No **T4**, `Ctrl+C`. No **T2**, `Ctrl+C`.
2. Volte `SIMULAR_FALHA = false` e salve.
3. No **T3**, devolva o ponteiro do grupo ao início (o mesmo comando do capítulo 5).
4. No **T2**, `make orders-dev`.

```
Mensagem 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 já foi processada: descartando como duplicata
Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 já foi processada: descartando como duplicata
Mensagem dc6fbd9d-7129-452b-9d4f-56134f6c4799 já foi processada: descartando como duplicata
Mensagem ff9bedea-a3bf-4783-b70b-426dcfbcacef já foi processada: descartando como duplicata
Mensagem d7e521ce-34e9-4194-86b1-d31860c9e07d processada: {"id": "0b5644b9-...
```

> **→ O que acabou de acontecer:** as quatro que já tinham dado certo foram descartadas; **só
> a que havia falhado** foi processada. Ninguém escolheu isso à mão — é a idempotência do
> capítulo 5 decidindo, pelo retorno 1 ou 0 do `registrarSeNova`.

**Ao terminar:** confirme que `SIMULAR_FALHA` está `false`. Nunca comite com `true`.

## Como provamos
**Lacuna: não existe teste automatizado das retentativas nem da DLT.** A prova é o
laboratório deste capítulo, à mão. Um teste de integração poderia cronometrar os intervalos e
afirmar que a mensagem aparece na DLT depois da 5ª tentativa.

## O que eu aprendi
1. Tentar de novo sem esperar é ruído; o **backoff exponencial** (1, 2, 4, 8 s) respeita a
   recuperação.
2. Descartar no fim é perder o evento; a **DLT** transforma a perda em guarda, com o motivo.
3. O rollback de cada tentativa é o que mantém a retentativa honesta.
4. A DLT não reprocessa nada: ela garante que a mensagem **não se perde**.

## Para fixar
<details><summary>1. Por que a DLT usa partição -1?</summary>
Para o Kafka escolher a partição. Repetir a partição original quebraria se a DLT tivesse
menos partições que o tópico de origem.
</details>

<details><summary>2. Por que foram 5 entregas se a configuração diz <code>RETENTATIVAS = 4</code>?</summary>
Porque são 1 tentativa original + 4 retentativas. As 4 esperas entre elas são 1, 2, 4 e 8 s.
</details>

<details><summary>3. A DLT garante que a mensagem será processada algum dia?</summary>
Não. Garante que ela não se perde. Processar exige alguém corrigir a causa e reenviar — e aí
a idempotência cuida de não duplicar o que já deu certo.
</details>

---
Anterior: [5. Idempotência](05-idempotencia.md) · Próximo:
[7. Concorrência e estoque](07-concorrencia-e-estoque.md)
