# O tópico que ninguém lê

*Capítulo 5 de 10 · 8 min de leitura · precisa do T1 e do T3*

O capítulo 1 apresentou a mensageria em linhas gerais e mostrou uma parede: o `ticket-orders`
não tem a tabela `evento`, então não existe `SELECT` que o salve. Alguém precisa contar para
ele. Aqui a ideia vira Kafka de verdade.

A primeira ideia de qualquer um — e foi a minha — é que o catálogo chame o pedidos por HTTP
quando um evento nascer. Este capítulo é sobre por que isso é pior do que parece, e termina
com uma coisa que eu achei estranha até entender: um tópico no Kafka que **ninguém lê**, e
que está certo assim.

- - -

O problema da chamada direta aparece no momento em que o terceiro interessado chega.

```mermaid
flowchart LR
    subgraph Direto["Chamada direta (acoplado)"]
        A["catalog"] -->|"HTTP"| B["orders"]
        A -->|"HTTP"| C["notificações"]
        A -->|"HTTP"| D["relatórios"]
    end
```

Se o serviço de notificações cai, **criar evento falha** — uma funcionalidade secundária
derruba a principal. A resposta ao usuário passa a esperar as três chamadas somadas. E cada
serviço novo que queira saber de eventos exige mudar o código do catálogo, que não tem nada
a ver com o assunto.

É o gerente que liga para cada departamento a cada novidade. A alternativa é um mural: o
catálogo **registra o fato** e responde `201`. Quem tem interesse lê quando puder.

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

Perguntei ao broker quais tópicos existiam:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list
```

```
__consumer_offsets
tickethigh.catalog.evento.criado
```

Um tópico de negócio só — o `__consumer_offsets` é interno do Kafka. Então removi um evento,
pegando um id de `GET /api/v1/eventos`:

```bash
curl -s -o /dev/null -w "DELETE %{http_code}\n" -X DELETE \
  http://localhost:8081/api/v1/eventos/14e37eea-17e5-4321-9566-0dbdaff2c807
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list
```

```
DELETE 204
__consumer_offsets
tickethigh.catalog.evento.criado
tickethigh.catalog.evento.removido      # não existia 10 segundos atrás
```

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

```
mensagem-id:a5b63a48-3067-4cf4-a74a-9ac906e80d23    {"id": "14e37eea-17e5-4321-9566-0dbdaff2c807",
 "nome": "Invalidacao", "local": "Teste", "dataHora": "2030-12-31T20:00:00", "descricao": null,
 "tiposIngresso": [{"id": "ed5168c6-...", "preco": 10.00, "nomeSetor": "Pista",
 "quantidadeDisponivel": 5}]}
[...] ERROR Error processing message, terminating consumer process
```

Duas partes. O **header** `mensagem-id`, que é um id **diferente** do id do evento — compare
os dois valores na saída acima, eles não têm nada a ver um com o outro. Guarde essa diferença,
porque ela é a chave do capítulo 7, e de onde esse id vem é o capítulo 6. E o **payload**, que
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
é uma promessa de resultado. Isso é o que dá a velocidade, e a velocidade tem quatro preços.

A **consistência eventual**: o pedidos vê o fato depois, não na mesma hora. **Duas gravações
sem commit comum**, banco e Kafka, que é o capítulo 6. A mensagem **pode duplicar**, porque
para nunca perder o Kafka aceita entregar mais de uma vez — capítulo 7. E a **falha
silenciosa**: se o leitor quebra, ninguém é avisado sem tratamento explícito, capítulo 8.

O `whenComplete` parece resolver o primeiro desses problemas, e é aí que a armadilha mora: ele
**informa** o resultado, mas não desfaz nada. Quando ele avisa que o Kafka não recebeu, o
`COMMIT` do banco já aconteceu. Saber da falha e não poder reagir a ela é uma forma
particularmente irritante de impotência, e é exatamente de onde o próximo capítulo começa.

- - -

Do que este capítulo afirma, duas coisas estão provadas automaticamente. O `EventoProducerTest`
(Mockito) garante que o registro sai com o tópico, o payload e o header `mensagem-id`, e que
quando o Kafka falha o `enviar` devolve um futuro **com erro** — essa segunda parte importa
mais do que parece, porque é ela que impede o relay do capítulo 6 de marcar um bilhete como
enviado sem ter sido. O `EventoKafkaIntegrationTest` prova que a mensagem chega mesmo a um
broker, usando um Kafka embutido.

```bash
cd ticket-catalog && ./gradlew test --tests '*EventoProducerTest'
```

Se você rodar isso, vai ver um `ERRO CRÍTICO ... Kafka não recebeu` no log. É de propósito: o
teste simula a falha. Um `ERROR` em log de teste nem sempre é problema real.

---
Anterior: [O leitor atrasado grava onde ninguém lê](04-solucoes-do-cache.md) · Próximo:
[Desliguei o Kafka e a API respondeu 201](06-dual-write-e-outbox.md)
