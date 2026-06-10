# Duplicate Message (mensagem duplicada)

*Capítulo 8 de 11 · 8 min de leitura · precisa do T1, do T2 (`make orders-dev`) e do T3*

O capítulo 7 terminou com uma promessa incômoda: a entrega é *at-least-once*, então a mesma
mensagem **vai** chegar mais de uma vez. Não é uma possibilidade remota a ser tratada algum
dia — é o funcionamento normal do sistema que acabamos de construir.

Então eu forcei o Kafka a reentregar tudo desde o começo e fui ver o que o `ticket-orders`
fazia.

- - -

Antes, a definição, que é mais curta do que o nome sugere: uma operação é **idempotente**
quando executá-la uma vez ou várias vezes produz o mesmo resultado.

"Definir o saldo para R$ 100" é idempotente — repita à vontade, o saldo fica 100. "Somar R$ 10
ao saldo" não é: cada repetição soma de novo. `DELETE /eventos/7` é idempotente, porque depois
da primeira vez o evento já não existe. `POST /pedidos` não é, porque cada repetição cria
outro pedido.

A ideia aqui é dar um nome próprio a cada mensagem. Esse nome é o header `mensagem-id`, que
apareceu no capítulo 6 e se revelou no capítulo 7 como o id do bilhete da outbox. O consumidor
guarda numa tabela `mensagens_processadas` os ids que já viu, e recusa os repetidos.

Com o pedidos no ar, criei um evento e vi a primeira passagem no T2:

```
INFO  EventoCriadoConsumer : Recebi a mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6
INFO  EventoService        : Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 processada: {"id": ...}
```

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c \
  "select count(*) as ids_processados from mensagens_processadas;"
```

```
 ids_processados
-----------------
               4
```

Quatro ids registrados, de quatro eventos criados ao longo dos capítulos anteriores. Agora o
laboratório.

## Mandando o Kafka reentregar tudo

O que eu queria reproduzir era o cenário do fim do capítulo 7: o relay caiu antes de marcar
`enviado_em` e republicou mensagens que já tinham sido entregues. Dá para forçar isso
diretamente, devolvendo o ponteiro do grupo consumidor ao início.

Primeiro `Ctrl+C` no T2 — o Kafka não deixa mexer no ponteiro de um grupo que tem leitor ativo.
Depois, no T3:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --group ticket-orders-group \
  --topic tickethigh.catalog.evento.criado --reset-offsets --to-earliest --execute
```

```
GROUP                TOPIC                            PARTITION  NEW-OFFSET
ticket-orders-group  tickethigh.catalog.evento.criado 0          0
```

E `make orders-dev` de novo no T2:

```
Mensagem 5acfbd53-508b-4641-b6b6-8b76e56a1cf0 já foi processada: descartando como duplicata
Mensagem 4c448bae-d0ed-4887-9d2d-8f5e29e7c6e6 já foi processada: descartando como duplicata
Mensagem dc6fbd9d-7129-452b-9d4f-56134f6c4799 já foi processada: descartando como duplicata
Mensagem ff9bedea-a3bf-4783-b70b-426dcfbcacef já foi processada: descartando como duplicata
```

As quatro voltaram, as quatro foram reconhecidas. E as duas confirmações que importam:

```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c \
  "select count(*) as ids_processados from mensagens_processadas;"
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group ticket-orders-group
```

```
 ids_processados
-----------------
               4          # continua 4: nenhuma linha nova

TOPIC                            PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG
tickethigh.catalog.evento.criado 0         4              4              0
```

A tabela continua com quatro linhas — nada foi reprocessado. E o `LAG 0` diz que o consumer
andou até o fim da fila: as duplicatas foram descartadas **com sucesso**, não com erro.

Essa diferença entre "descartar com sucesso" e "descartar com erro" parece detalhe de
vocabulário e é a coisa mais importante desta página. Se o consumer lançasse exceção ao ver
uma duplicata, o Kafka entenderia que o processamento falhou e reentregaria a mesma mensagem
para sempre. Descartar sem exceção é o que faz o offset avançar.

## O código inteiro é um número

```java
// ticket-orders/.../app/service/EventoService.java:22
@Transactional  // registro do ID e processamento no MESMO "tudo ou nada"
public void processarEventoCriado(UUID idMensagem, String payload) {
  if (mensagemProcessadaRepository.registrarSeNova(idMensagem) == 0) {
    log.warn("Mensagem {} já foi processada: descartando como duplicata", idMensagem);
    return;   // retornar SEM exceção = sucesso para o Kafka (o offset avança)
  }
  // ...processa; se lançar exceção, o rollback apaga o ID registrado acima
}
```

A decisão toda é aquele `== 0`, e o número vem daqui:

```java
// ticket-orders/.../domain/repository/MensagemProcessadaRepository.java:14
@Modifying
@Transactional(propagation = Propagation.MANDATORY)
@Query(value = "INSERT INTO mensagens_processadas (id) VALUES (:id) ON CONFLICT (id) DO NOTHING",
       nativeQuery = true)
int registrarSeNova(@Param("id") UUID id);
```

Devolve 1 se o id é novo e 0 se já existia. O `@Modifying` é o que avisa o Spring Data de que a
`@Query` altera dados e não é um `select` — é ele que permite devolver `int` com as linhas
afetadas.

```mermaid
flowchart TD
    A["Mensagem chega"] --> B["Abre transação"]
    B --> C{"registrarSeNova(id)"}
    C -->|"0: já existia"| D["Descarta como duplicata"] --> E["Commit: offset avança"]
    C -->|"1: inseriu"| F{"Processa"}
    F -->|ok| E
    F -->|erro| G["Rollback: o ID some"] --> H["Kafka reentrega"] --> A
```

## O jeito errado perde mensagens, e perde em silêncio

Imagine um caixa que carimba "PAGO" **antes** de processar o pagamento. Se o sistema cair no
meio, o comprovante volta carimbado, é recusado como já pago, e a conta nunca é paga por
ninguém.

É exatamente o que acontece se o registro do id for confirmado numa transação própria, separada
do processamento:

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

É o mesmo defeito do dual-write, agora do lado de quem consome. E é silencioso de um jeito
particularmente ruim: a segunda entrega "dá certo", então o log fica limpo e a falha da
primeira desaparece.

É por isso que o `@Transactional` está no service e o `MANDATORY` está no repositório. Eles não
são decoração: obrigam o registro do id e o processamento a dividirem o mesmo destino. Se o
processamento falha, o rollback apaga o id, e a retentativa seguinte é uma tentativa de
verdade.

Três armadilhas específicas aparecem no caminho de quem tenta escrever isso.

Capturar a exceção de chave duplicada **não funciona no PostgreSQL**, porque lá um comando que
falha marca a transação inteira como abortada — mesmo capturando a exceção, o commit seguinte
falha também. Por isso `ON CONFLICT DO NOTHING` e olhar o retorno, em vez de `try/catch`.

Registrar com `save()` também não funciona: com o id já preenchido, o `save` do Spring Data faz
*merge*, que vira `UPDATE`, e a chave nunca recusa nada. Tem que ser `INSERT` explícito.

E o consumer não deve tocar no repositório. Ele só traduz a mensagem; a transação fica no
service. Por isso ele é minúsculo:

```java
// ticket-orders/.../infra/messaging/EventoCriadoConsumer.java:22
@KafkaListener(topics = KafkaTopics.EVENTO_CRIADO)
public void consumir(ConsumerRecord<String, String> mensagem) {
  UUID idMensagem = lerIdMensagem(mensagem);     // só lê o header e o payload
  log.info("Recebi a mensagem {}", idMensagem);
  eventoService.processarEventoCriado(idMensagem, mensagem.value());
}
```

Vale notar que `KafkaTopics` e `MensagemHeaders` do pedidos são **cópias** das do catálogo.
Serviços não compartilham código: o contrato é duplicado de propósito e muda nos dois lados
juntos, como o capítulo 1 estabeleceu.

- - -

Dois testes unitários provam a lógica: `EventoServiceTest` do orders verifica que mensagem
nova é registrada e processada, e que duplicata é descartada **sem lançar exceção** — essa
segunda asserção é a que protege o `LAG 0`.

O que eles **não** provam é o rollback. Que o id some quando o processamento falha depende da
transação real do banco, e um mock não tem transação. Hoje isso só aparece no laboratório do
capítulo 9; um teste de integração com Postgres de verdade fecharia a lacuna.

A frase que eu levo é que quem decide duplicata é um comando que devolve 1 ou 0, não uma
exceção — e essa escolha de "linhas afetadas como decisão de negócio" vai reaparecer no
capítulo 10, resolvendo um problema que não tem nada a ver com mensageria.

---
Anterior: [Dual Write (gravação dupla)](../07-dual-write-e-outbox/07-dual-write-e-outbox.md) · Próximo:
[Silent Failure (falha silenciosa)](../09-falhas-retentativas-e-dlt/09-falhas-retentativas-e-dlt.md)
