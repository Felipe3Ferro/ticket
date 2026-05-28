# 3. Mensageria e Kafka

Quando um evento é criado, outros serviços precisam saber — e o capítulo 1 mostrou que eles
não podem simplesmente consultar o `ticketdb`. Aqui você vê um tópico **nascer** e a
mensagem chegar ao broker.

Bancada: [`00-indice.md`](00-indice.md) (T1 e T3).

## O que eu quero entender
- Por que o catálogo não pode simplesmente chamar o pedidos por HTTP?
- Que palavras do Kafka eu preciso conhecer para ler o resto do caderno?
- O que o assíncrono cobra em troca da velocidade?

## O problema: acoplamento

```mermaid
flowchart LR
    subgraph Direto["Chamada direta (acoplado)"]
        A["catalog"] -->|"HTTP"| B["orders"]
        A -->|"HTTP"| C["notificações"]
        A -->|"HTTP"| D["relatórios"]
    end
```

| Consequência | Exemplo |
|--------------|---------|
| Dependência de disponibilidade | Se `notificações` cai, **criar evento falha** |
| Lentidão somada | A resposta ao usuário espera as três chamadas |
| Conhecimento demais | Um serviço novo exige **mudar o catálogo** |

Analogia: um gerente que liga para cada departamento a cada novidade. A alternativa é um
**mural de avisos**.

## A ideia: publicar o fato e seguir

```mermaid
flowchart LR
    CAT["catalog"] -->|"publica: evento criado"| T{{"tópico<br/>evento.criado"}}
    T --> O["orders"]
    T -.-> N["notificações<br/>(futuro)"]
    T -.-> R["relatórios<br/>(futuro)"]
```

O catálogo **registra o fato** e responde `201`. Quem tem interesse lê quando puder. O
catálogo não sabe quem lê, nem quantos leem; um leitor novo entra sem mexer nele.

**Por que "fato"?** Uma mensagem pode ser de dois tipos:

| Tipo | Diz | Exemplo | Quem recebe |
|------|-----|---------|-------------|
| **Comando** | "faça isto" (imperativo) | `CriarPedido` | Um destinatário certo, que pode recusar |
| **Fato** (ou *evento*) | "isto **aconteceu**" (passado) | `EventoCriado` | Qualquer interessado; já ocorreu, não há o que recusar |

É por isso que o tópico se chama `evento.criado` (passado) e não `criar.evento`. Um fato não
depende de quem o lê — e é isso que mantém o desacoplamento.

## Faça acontecer: um tópico nascendo

No **T3**, pergunte ao broker que tópicos existem:

```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list
```

```
__consumer_offsets
tickethigh.catalog.evento.criado
```

Só um tópico de negócio (o `__consumer_offsets` é interno do Kafka). Agora **remova** um
evento — pegue o id de `GET /api/v1/eventos`:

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
tickethigh.catalog.evento.removido      # → não existia 10 segundos atrás
```

> **→ O que acabou de acontecer:** o tópico `evento.removido` **passou a existir** porque
> alguém publicou nele pela primeira vez. Ninguém o criou à mão, e **ninguém o lê**: não há
> consumidor desse tópico no projeto. Publicar sem ter leitor é exatamente o ponto — o
> catálogo não sabe quem lê, nem se alguém lê.

## Faça acontecer: a mensagem, por dentro

Leia o tópico desde o começo, pedindo para mostrar os headers:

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

> **→ O que acabou de acontecer:** a mensagem tem duas partes.
> - O **header** `mensagem-id` — um id **diferente** do id do evento. Guarde essa diferença:
>   ela é a chave do capítulo 5. De onde esse id vem é o capítulo 4.
> - O **payload**, que é o `EventoResponseDTO` serializado como JSON — e **nunca** a entidade
>   JPA, para que mudar o banco não quebre quem lê.
>
> O `ERROR ... terminating consumer process` no fim é só o `--timeout-ms 5000` encerrando o
> comando depois de 5 segundos sem mensagem nova. **Não é falha.**

## As palavras do Kafka

| Termo | Em uma linha |
|-------|--------------|
| **Broker** | O servidor do Kafka que guarda e entrega mensagens (aqui, um só) |
| **Tópico** | Categoria de mensagens, com nome (`tickethigh.catalog.evento.criado`) |
| **Partição** | A fila real dentro do tópico: um log só de acréscimo, com posições |
| **Producer** | Quem escreve no tópico (`EventoProducer`) |
| **Consumer** | Quem lê (`EventoCriadoConsumer`) |
| **Consumer group** | Identifica o leitor; o Kafka guarda **por grupo** até onde ele leu (`ticket-orders-group`) |
| **Offset** | A posição da próxima mensagem a ler |
| **Header** | Metadado fora do conteúdo; aqui, `mensagem-id` |

## Os fatos que o catálogo anuncia

Quatro, todos em constantes — nunca texto solto:

```java
// ticket-catalog/.../infra/config/KafkaTopics.java:5
public static final String EVENTO_CRIADO = "tickethigh.catalog.evento.criado";
public static final String EVENTO_REMOVIDO = "tickethigh.catalog.evento.removido";
public static final String TIPO_INGRESSO_CRIADO = "tickethigh.catalog.tipo_ingresso.criado";
public static final String TIPO_INGRESSO_REMOVIDO = "tickethigh.catalog.tipo_ingresso.removido";
```

Hoje só `evento.criado` tem leitor (o `ticket-orders`). Os outros três existem e ficam
guardados, esperando um interessado que pode nunca chegar — e isso não é desperdício, é o
desacoplamento funcionando.

## O que o assíncrono custa

```java
// ticket-catalog/.../infra/messaging/EventoProducer.java:21
public CompletableFuture<SendResult<String, String>> enviar(
    String topico, UUID idMensagem, String mensagem) {
  ProducerRecord<String, String> registro = new ProducerRecord<>(topico, mensagem);
  registro.headers().add(MensagemHeaders.ID_MENSAGEM, idMensagem.toString().getBytes(UTF_8));

  return kafkaTemplate.send(registro)            // [caderno] volta na hora, sem esperar o broker
      .whenComplete((result, ex) -> { ... });    // [caderno] roda depois, quando o broker responde
}
```

`send` **não espera** o broker: entrega a uma fila interna e devolve um `CompletableFuture`,
uma promessa de resultado. Isso dá velocidade e cobra:

| Custo | O que significa |
|-------|-----------------|
| **Consistência eventual** | O pedidos vê o fato *depois*, não na mesma hora |
| **Gravar em dois lugares** | Banco e Kafka são duas gravações, sem commit comum (capítulo 4) |
| **Mensagem pode duplicar** | Para nunca perder, o Kafka aceita entregar mais de uma vez (capítulo 5) |
| **Falha silenciosa** | Se o leitor falha, ninguém é avisado sem tratamento (capítulo 6) |

O `whenComplete` **informa** o resultado, mas não desfaz nada — e é essa impotência que abre
o próximo capítulo.

## Como provamos
| Teste | Tipo | Prova |
|-------|------|-------|
| `EventoProducerTest` | Unitário (Mockito) | O registro sai com o tópico, o payload e o header `mensagem-id`; se o Kafka falha, `enviar` devolve um futuro **com erro** |
| `EventoKafkaIntegrationTest` | Integração (Kafka embutido) | A mensagem realmente chega a um broker |

```bash
cd ticket-catalog && ./gradlew test --tests '*EventoProducerTest'
```

O segundo teste de `EventoProducerTest` registra no log `ERRO CRÍTICO ... Kafka não recebeu`
**de propósito**: ele simula a falha. Um `ERROR` no log de teste nem sempre é problema real.

## O que eu aprendi
1. Acoplamento direto liga a **disponibilidade** de um serviço à de todos os que ele chama.
2. Publicar um **fato** desacopla quem produz de quem consome — tanto que o tópico pode
   existir sem nenhum leitor.
3. A mensagem tem **header** (o `mensagem-id`) e **payload** (um DTO em JSON).
4. Assíncrono ganha velocidade e perde a certeza imediata do resultado.

## Para fixar
<details><summary>1. O que acontece com a criação de evento se um consumer está fora do ar?</summary>
Nada: o catálogo só publica. A mensagem espera no tópico até o consumer voltar. Você viu o
caso extremo: <code>evento.removido</code> não tem consumer nenhum e funciona igual.
</details>

<details><summary>2. Por que <code>send()</code> devolve um <code>CompletableFuture</code> e não o resultado?</summary>
Porque o envio é assíncrono: o resultado só existe depois que o broker confirma. O
<code>whenComplete</code> avisa quando isso acontece, mas não consegue desfazer nada.
</details>

<details><summary>3. O <code>mensagem-id</code> do header é o id do evento?</summary>
Não — você viu os dois valores diferentes na mesma mensagem. Ele identifica a
<em>mensagem</em>, e de onde vem é o próximo capítulo.
</details>

---
Anterior: [2. Cache](02-cache-leitura-sob-carga.md) · Próximo:
[4. Dual-write e Outbox](04-dual-write-e-outbox.md)
