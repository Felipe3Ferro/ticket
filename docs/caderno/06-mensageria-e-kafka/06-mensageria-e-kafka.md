# O tópico que ninguém lê

*Capítulo 6 de 11 · 8 min de leitura · precisa do T1, do T2 e do T3, com pelo menos um evento criado*

O [capítulo 5](../05-problema-da-chamada-direta/05-problema-da-chamada-direta.md) mostrou o problema: avisando o pedidos por
HTTP, o catálogo herda a queda e a lentidão dele, e cada serviço novo mexe no código do
catálogo. A conclusão foi que o catálogo não precisa da **resposta** do pedidos, só que ele
**fique sabendo**. Aqui entra a solução, o Kafka.

- - -

Se a chamada direta é uma ligação telefônica, a alternativa é um mural: o catálogo **registra o
fato** e responde `201`. Quem tem interesse lê quando puder.

```mermaid
flowchart LR
    CAT["catalog"] -->|"publica: evento criado"| T{{"tópico<br/>evento.criado"}}
    T --> O["orders"]
    T -.-> N["notificações<br/>(futuro)"]
    T -.-> R["relatórios<br/>(futuro)"]
```

A palavra "fato" é escolhida de propósito, porque uma mensagem pode ser de dois tipos
bem diferentes. Um **comando** diz "faça isto", no imperativo, tem um destinatário certo e
pode ser recusado — `CriarPedido`. Um **fato** diz "isto aconteceu", no passado, vale para
qualquer interessado, e não há o que recusar: já ocorreu. É por isso que o tópico se chama
`evento.criado` e não `criar.evento`. Um fato não depende de quem o lê, e é justamente essa
independência que mantém o desacoplamento.

## Vendo um tópico nascer

Para repetir os comandos abaixo, monte a [bancada do índice](../00-indice.md#antes-de-começar-a-bancada):
infra no ar, catálogo no T1 e pedidos no T2. A bancada **não cria nenhum evento**, então crie
um agora, no **T3** (o terminal livre para digitar):

```bash
curl -s -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"Show do Caderno","dataHora":"2030-12-31T20:00:00","local":"Estadio Teste",
       "tiposIngresso":[{"nomeSetor":"Pista","preco":100.00,"quantidadeDisponivel":50}]}'
```

A resposta é o evento criado, com o campo `id`. **Guarde esse id**: ele é usado mais abaixo,
no `DELETE`. Criar o evento é também o que faz o catálogo publicar no Kafka e o tópico
`evento.criado` nascer.

Perguntei ao broker quais tópicos existiam:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list
```

| Parte do comando | O que faz |
|------------------|-----------|
| `docker exec ticket-kafka-1` | Roda o comando que vem depois **dentro do container** do Kafka. A ferramenta não está instalada na sua máquina |
| `/opt/kafka/bin/kafka-topics.sh` | O programa do Kafka que cria, lista e apaga tópicos |
| `--bootstrap-server localhost:9092` | O endereço do broker, visto de dentro do container |
| `--list` | Só imprime o nome de cada tópico, um por linha |

```
__consumer_offsets
tickethigh.catalog.evento.criado
```

| Linha da saída | O que é | Quando passa a existir |
|----------------|---------|------------------------|
| `__consumer_offsets` | Tópico **interno** do Kafka: a caderneta onde ele anota, por consumer group, até onde cada leitor já leu | Quando o primeiro consumer se conecta, isto é, quando o pedidos (T2) sobe |
| `tickethigh.catalog.evento.criado` | O tópico de negócio dos eventos criados | Quando o catálogo publica o primeiro evento criado |

A lista depende do que já rodou. Um Kafka recém-criado, com nada rodando, devolve **nada**:
nenhum tópico existe até alguém usar. E os volumes do Docker guardam os tópicos entre uma
subida e outra, então tópicos de execuções anteriores (como `evento.removido`) já aparecem na
primeira listagem. O texto abaixo parte de um Kafka em que só `evento.criado` existe.

Então removi um evento. Para repetir, use o `id` do evento que você criou acima. Se perdeu
o id, ele aparece na lista:

```bash
curl -s http://localhost:8081/api/v1/eventos
```

O id do comando abaixo é do evento que eu criei e **não existe no seu banco**: com ele a
resposta é `DELETE 404` (evento não encontrado), nada é removido e nada é publicado. Troque
pelo seu:

```bash
curl -s -o /dev/null -w "DELETE %{http_code}\n" -X DELETE \
  http://localhost:8081/api/v1/eventos/14e37eea-17e5-4321-9566-0dbdaff2c807
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list
```

| Parte do `curl` | O que faz |
|-----------------|-----------|
| `-s` | Silencioso: sem barra de progresso |
| `-o /dev/null` | Joga fora o corpo da resposta |
| `-w "DELETE %{http_code}\n"` | Imprime só o código HTTP, com o texto `DELETE` na frente |
| `-X DELETE` | Usa o método `DELETE` (remover) em vez do `GET` padrão |

```
DELETE 204
__consumer_offsets
tickethigh.catalog.evento.criado
tickethigh.catalog.evento.removido      # não existia 10 segundos atrás
```

`204` quer dizer "feito, e não há corpo para devolver": o evento foi removido. As três linhas
seguintes são a mesma listagem de antes, agora com uma a mais.

O tópico `evento.removido` passou a existir porque alguém publicou nele pela primeira vez.
Ninguém o criou à mão, não há script de setup, não há migration de tópico.

E aqui está a parte que eu demorei a aceitar: **ninguém lê esse tópico**. Não existe consumidor
de `evento.removido` em nenhum lugar do projeto. A mensagem está lá, guardada, sem leitor.

Isso parecia desperdício e é o contrário. O catálogo não sabe quem lê, não sabe se alguém lê,
e não muda de comportamento por causa disso. O dia em que um serviço de notificações precisar
saber de remoções, ele se inscreve no tópico e lê o histórico inteiro — sem que uma linha do
catálogo mude. O tópico vazio de leitores é o desacoplamento funcionando no caso extremo.

## A mensagem por dentro

Li o tópico desde o começo, pedindo os headers:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic tickethigh.catalog.evento.removido \
  --from-beginning --property print.headers=true --timeout-ms 5000
```

| Parte do comando | O que faz |
|------------------|-----------|
| `kafka-console-consumer.sh` | Um consumer de linha de comando: lê mensagens de um tópico e imprime |
| `--topic tickethigh.catalog.evento.removido` | De qual tópico ler |
| `--from-beginning` | Começa da **primeira** mensagem guardada. Sem isso, só mostraria as que chegassem depois |
| `--property print.headers=true` | Imprime os headers antes do conteúdo |
| `--timeout-ms 5000` | Desiste e encerra se passarem 5 segundos sem mensagem nova |

```
mensagem-id:a5b63a48-3067-4cf4-a74a-9ac906e80d23    {"id": "14e37eea-17e5-4321-9566-0dbdaff2c807",
 "nome": "Invalidacao", "local": "Teste", "dataHora": "2030-12-31T20:00:00", "descricao": null,
 "tiposIngresso": [{"id": "ed5168c6-...", "preco": 10.00, "nomeSetor": "Pista",
 "quantidadeDisponivel": 5}]}
[...] ERROR Error processing message, terminating consumer process
```

Duas partes. O **header** `mensagem-id`, que é um id **diferente** do id do evento — compare
os dois valores na saída acima, eles não têm nada a ver um com o outro. Guarde essa diferença,
porque ela é a chave do capítulo 8, e de onde esse id vem é o capítulo 7. E o **payload**, que
é o `EventoResponseDTO` serializado como JSON, nunca a entidade JPA — assim mudar uma coluna
do banco não quebra quem lê do outro lado.

Aquele `ERROR ... terminating consumer process` no fim é só o `--timeout-ms 5000` encerrando o
comando depois de 5 segundos sem mensagem nova. Não é falha.

Com a mensagem na mão, as palavras do Kafka deixam de ser abstratas:

| Termo | Em uma linha |
|-------|--------------|
| **Broker** | O servidor que guarda e entrega mensagens (aqui, um só) |
| **Tópico** | Categoria de mensagens, com nome (`tickethigh.catalog.evento.criado`) |
| **Partição** | A fila real dentro do tópico: um log só de acréscimo, com posições |
| **Producer** | Quem escreve (`EventoProducer`) |
| **Consumer** | Quem lê (`EventoCriadoConsumer`) |
| **Consumer group** | Identifica o leitor; o Kafka guarda **por grupo** até onde ele leu (`ticket-orders-group`) |
| **Offset** | A posição da próxima mensagem a ler |
| **Header** | Metadado fora do conteúdo; aqui, o `mensagem-id` |

O catálogo anuncia quatro fatos, todos em constantes e nunca em texto solto:

```java
// ticket-catalog/.../infra/config/KafkaTopics.java:5
public static final String EVENTO_CRIADO = "tickethigh.catalog.evento.criado";
public static final String EVENTO_REMOVIDO = "tickethigh.catalog.evento.removido";
public static final String TIPO_INGRESSO_CRIADO = "tickethigh.catalog.tipo_ingresso.criado";
public static final String TIPO_INGRESSO_REMOVIDO = "tickethigh.catalog.tipo_ingresso.removido";
```

Dos quatro, só `evento.criado` tem leitor hoje. Os outros três ficam guardados esperando um
interessado que pode nunca chegar.

## O que o assíncrono cobra

```java
// ticket-catalog/.../infra/messaging/EventoProducer.java:21
public CompletableFuture<SendResult<String, String>> enviar(
    String topico, UUID idMensagem, String mensagem) {
  ProducerRecord<String, String> registro = new ProducerRecord<>(topico, mensagem);
  registro.headers().add(MensagemHeaders.ID_MENSAGEM, idMensagem.toString().getBytes(UTF_8));

  return kafkaTemplate.send(registro)            // volta na hora, sem esperar o broker
      .whenComplete((result, ex) -> { ... });    // roda depois, quando o broker responde
}
```

O `send` não espera o broker: entrega a uma fila interna e devolve um `CompletableFuture`, que
é uma promessa de resultado. Isso é o que dá a velocidade, e a velocidade tem quatro preços:

1. **Consistência eventual**: o pedidos vê o fato depois, não na mesma hora. Nesse intervalo os
   dois serviços **discordam**: o evento já existe no catálogo, e o pedidos ainda não o conhece.
   Com tudo no ar, isso dura cerca de 1 segundo. Com o pedidos fora do ar, a mensagem espera
   por ele no Kafka, mas não para sempre: o broker a guarda por 7 dias, por padrão, e depois a
   **descarta**, mesmo que ninguém a tenha lido.
2. **Duas gravações sem commit comum**: o `@Transactional` só vale para o banco, então banco e
   Kafka podem divergir. Ou o evento é salvo e ninguém é avisado (**evento perdido**), ou o
   aviso sai e o `COMMIT` falha (**evento fantasma**: o pedidos conhece um evento que não
   existe). A solução é o [capítulo 7](../07-dual-write-e-outbox/07-dual-write-e-outbox.md).
3. **Mensagem duplicada**: se o serviço cai depois de fazer o trabalho e antes de anotar que
   fez, ele repete ao voltar. O projeto aceita isso porque repetida dá para descartar, e
   perdida não dá para recuperar. A ordem dos dois passos é uma escolha:

   | Ordem | Garantia | Risco |
   |-------|----------|-------|
   | Trabalho e depois anotação (**a nossa**) | *At-least-once*: pelo menos uma vez | Repetir |
   | Anotação e depois trabalho | *At-most-once*: no máximo uma vez | Perder |

   Quem descarta a repetida é o consumer ([capítulo 8](../08-idempotencia/08-idempotencia.md)).
4. **Falha silenciosa**: se o pedidos dá erro ao processar a mensagem, o catálogo não fica
   sabendo, porque já respondeu `201`. Por padrão, o Spring Kafka tenta 10 vezes, desiste e
   avança para a próxima: a mensagem se perde e só sobra uma linha no log. A solução é guardar
   a mensagem que falhou, com o motivo, antes de avançar
   ([capítulo 9](../09-falhas-retentativas-e-dlt/09-falhas-retentativas-e-dlt.md)).

O `whenComplete` parece resolver o segundo desses problemas, e é aí que a armadilha mora: ele
**informa** o resultado, mas não desfaz nada. Quando ele avisa que o Kafka não recebeu, o
`COMMIT` do banco já aconteceu. Saber da falha e não poder reagir a ela é uma forma
particularmente irritante de impotência, e é exatamente de onde o próximo capítulo começa.

## Reproduzindo sem o terminal

O laboratório acima foi feito à mão. O
[`EventoKafkaIntegrationTest`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/infra/messaging/EventoKafkaIntegrationTest.java)
faz o mesmo caminho sozinho, com um **Kafka embutido** (um broker de verdade que o teste liga
e desliga). Precisa do Docker, porque sobe também Postgres e Redis descartáveis:

```bash
cd ticket-catalog && ./gradlew test --tests '*.EventoKafkaIntegrationTest' -i | grep LAB
```

```
[LAB] lido do broker: topico=tickethigh.catalog.evento.criado
      mensagem-id=38e7cb66-c4a7-4664-bbfc-3a40338c8dfd payload={"nome":"Show de Rock"}
```

É a mesma coisa que o `kafka-console-consumer.sh` mostrou: o header `mensagem-id` fora do
conteúdo e o JSON como payload.

| No terminal | No teste |
|-------------|----------|
| `POST /eventos` faz o catálogo publicar | Chama `eventoProducer.enviar(...)` direto |
| `kafka-console-consumer.sh --from-beginning` | Um consumer próprio lê o tópico (`KafkaTestUtils.getRecords`) |
| Conferir o header `mensagem-id` e o JSON | Asserção do payload e do header `ID_MENSAGEM` |

Duas coisas o teste **não** prova. Ele cria o tópico de antemão (`topics = ...` no
`@EmbeddedKafka`), então não mostra o tópico nascendo na primeira publicação. E chama o producer
direto, sem passar pelo `POST`, que é o caminho do capítulo 7. Essas duas ficam provadas só
pelo laboratório manual.

---
Anterior: [O pedidos caiu e eu não consegui criar um evento](../05-problema-da-chamada-direta/05-problema-da-chamada-direta.md) ·
Próximo: [Dual Write (gravação dupla)](../07-dual-write-e-outbox/07-dual-write-e-outbox.md)
