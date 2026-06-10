# Por que esta plataforma existe

*Capítulo 1 de 11 · 8 min de leitura · não precisa rodar nada, só o `\dt` da última seção usa o T3*

O TicketHigh vende ingressos. Vender ingresso parece fácil até o minuto em que abre a venda de
um show muito esperado: dezenas de milhares de pessoas apertam o mesmo botão ao mesmo tempo.

Este projeto não é sobre "como fazer um CRUD de eventos". É um laboratório para estudar o que
acontece com um sistema quando três coisas pioram juntas: **o tempo de resposta**, **a
quantidade de usuários** e **a chance de alguma peça falhar**. Este capítulo apresenta as
duas primeiras dores e a ferramenta que o projeto usa contra cada uma. Os problemas que essas
ferramentas criam ficam para os capítulos seguintes.

- - -

## Três palavras antes de começar

| Termo | Significado |
|-------|-------------|
| **Endpoint** | Um endereço da API que responde a um pedido. `GET /api/v1/eventos` é o endpoint que lista os eventos |
| **Tempo de resposta** (latência) | Quanto tempo passa entre o usuário pedir e a resposta chegar. Se passa de poucos segundos, o usuário desiste |
| **Escalabilidade** | Quanto o sistema aguenta crescer em usuários sem piorar o tempo de resposta (nem cair) |

Um sistema escala bem quando **dobrar os usuários não dobra a lentidão**. É essa a régua usada
em todo o caderno.

## Problema 1: todo mundo bate no mesmo endpoint

Imagine que a venda abriu. Cada pessoa abre a página do show, e a página faz o mesmo pedido:
"me dê os dados do evento". Mil pessoas, mil pedidos idênticos.

Cada pedido chega ao **servidor da aplicação** (aqui, um programa Java feito com Spring Boot),
que consulta o **banco de dados** — o programa especializado em guardar e buscar dados com
segurança (aqui, o PostgreSQL). Parece justo: cada pedido, uma consulta.

```mermaid
flowchart LR
    U1["Usuário 1"] --> A["Aplicação"]
    U2["Usuário 2"] --> A
    U3["..."] --> A
    U4["Usuário 1000"] --> A
    A -->|"1000 consultas<br/>idênticas"| DB[("Banco de dados<br/>GARGALO")]
```

O problema é que as duas pontas não escalam do mesmo jeito:

- **A aplicação é fácil de multiplicar.** Ela não guarda nada; se um servidor não dá conta,
  você liga mais três iguais.
- **O banco é difícil de multiplicar.** Ele guarda a verdade — o estoque, os pedidos — e dois
  bancos com a mesma verdade precisam concordar entre si, o que custa caro. Além disso, ele
  aceita um número limitado de conexões ao mesmo tempo.

Cria-se um **gargalo**: o ponto estreito por onde tudo precisa passar. Podem existir cem
servidores de aplicação, mas se todos esperam na fila do mesmo banco, a velocidade do sistema
é a velocidade do banco. E o pior: ele está sendo usado para responder mil vezes a mesma
pergunta, cuja resposta só muda de vez em quando.

### A solução: cache

**Cache** é uma cópia da resposta guardada num lugar mais rápido. Em vez de perguntar ao banco
mil vezes, pergunta-se uma vez e a resposta fica guardada; as 999 seguintes leem a cópia.

Aqui o cache é o **Redis**: um programa que guarda dados na **memória RAM**, em pares
"chave → valor". Memória é ordens de grandeza mais rápida que disco, e o Redis não faz as
consultas complexas de um banco — só responde "tenho essa chave?".

```mermaid
flowchart LR
    U["1000 usuários"] --> A["Aplicação"]
    A --> R[("Redis<br/>memória")]
    R -. "só na 1ª vez" .-> DB[("Banco de dados")]
```

O ganho é medido, não prometido: o capítulo 2 mostra a mesma leitura caindo de 304 ms para
3 ms. O preço aparece no capítulo 3: a cópia pode ficar **velha**.

## Problema 2: quando outro sistema está fora do ar, ou lento

O segundo problema aparece quando uma operação precisa **avisar outros sistemas**. Quando um
evento é criado, o catálogo precisa que o serviço de pedidos fique sabendo. A ideia mais
direta é o catálogo chamar o pedidos, esperar a resposta e só então responder ao usuário.

```mermaid
sequenceDiagram
    participant U as Usuário
    participant C as Catálogo
    participant P as Pedidos
    U->>C: criar evento
    C->>P: avise-o (e espere)
    Note over P: fora do ar<br/>ou lento
    P--xC: sem resposta
    C--xU: erro, ou espera longa
```

Duas coisas ruins acontecem. Se o pedidos está **fora do ar**, criar um evento falha — um
problema do pedidos derrubou uma função do catálogo. Se está **lento**, o usuário espera o
tempo dele somado ao do catálogo. Com muita gente chegando, essas esperas empilham conexões
abertas e o próprio catálogo trava, mesmo estando saudável. Em sistemas assim, a falha de uma
peça se espalha pelas outras.

### A solução: mensageria

**Mensageria** troca "ligar e esperar atender" por "deixar um recado numa caixa de correio".
Quem tem o aviso a dar o deposita e segue em frente; quem precisa do aviso o retira quando
puder. Os dois não precisam estar de pé ao mesmo tempo.

Aqui a caixa de correio é o **Apache Kafka**. Os papéis são poucos:

| Termo | Papel |
|-------|-------|
| **Mensagem** | O recado: um texto JSON dizendo "o evento X foi criado" |
| **Tópico** | A caixa de correio, com nome — por exemplo `tickethigh.catalog.evento.criado` |
| **Produtor** | Quem deposita mensagens no tópico (o catálogo) |
| **Consumidor** | Quem lê mensagens do tópico no seu ritmo (o pedidos) |
| **Broker** | O servidor Kafka que guarda as mensagens enquanto ninguém as leu |

```mermaid
flowchart LR
    C["Catálogo<br/>(produtor)"] -->|"1. deposita e<br/>responde ao usuário"| K{{"Tópico no Kafka<br/>guarda a mensagem"}}
    K -->|"2. quando puder"| P["Pedidos<br/>(consumidor)"]
```

Dois efeitos mudam o jogo. O catálogo responde ao usuário **sem esperar** o pedidos: o
tempo de resposta deixa de depender dele. E se o pedidos estiver fora do ar, a mensagem
**espera no Kafka** e é lida quando ele voltar. Um terceiro serviço interessado em eventos
lê o mesmo tópico, sem mudar uma linha do catálogo. O capítulo 6 mostra isso funcionando.

## O mapa da plataforma

Com as duas ferramentas, a plataforma ficou assim:

```mermaid
flowchart LR
    U["Cliente HTTP"] --> CAT["ticket-catalog :8081<br/>eventos e ingressos"]
    CAT --> PG1[("ticketdb :5432")]
    CAT --> R[("Redis :6379")]
    CAT -. "mensagem: evento criado" .-> K{{"Kafka :9092"}}
    K -. "lê" .-> ORD["ticket-orders :8082<br/>pedidos"]
    ORD --> PG2[("ordersdb :5433")]
```

Linha cheia é chamada direta: quem chama espera a resposta. Linha pontilhada é assíncrona:
quem envia não espera.

São **dois serviços**, cada um um programa à parte, e cada um com **seu próprio banco**. Dá
para provar a separação perguntando aos dois bancos que tabelas eles têm (precisa de
`make infra-up`; veja o [índice](../00-indice.md)):

```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb -c '\dt'
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb -c '\dt'
```

```
 ticketdb:  evento · flyway_schema_history · outbox_eventos · tipo_ingresso
 ordersdb:  flyway_schema_history · mensagens_processadas
```

O `ordersdb` não tem a tabela `evento`. Não é permissão negada: **a tabela não existe naquele
lado**. Se o pedidos quiser saber de um evento, não há `SELECT` possível — alguém precisa
*contar* para ele, e esse "contar" é o Kafka. A separação serve a mesma meta do capítulo:
uma falha ou uma sobrecarga num serviço não derruba o outro. As regras que mantêm isso:

- **Um banco por serviço.** Um nunca lê nem escreve no banco do outro.
- **Nenhum código compartilhado.** O combinado entre os dois (nome do tópico, formato do JSON)
  é copiado como constante em cada lado: `KafkaTopics` e `MensagemHeaders`.
- **Conversa só por Kafka**, nunca por chamada direta.

## O que cada ferramenta cobra

Cache e mensageria resolvem as duas dores, e cada uma abre problemas novos. Eles são o resto
do caderno:

| Ferramenta | O que ganha | O problema que abre | Capítulo |
|------------|-------------|---------------------|----------|
| Cache | Tempo de resposta, alívio do banco | Dado velho; atualizações concorrentes | [2](../02-cache-leitura-sob-carga/02-cache-leitura-sob-carga.md), [3](../03-problemas-do-cache/03-problemas-do-cache.md) e [4](../04-solucoes-do-cache/04-solucoes-do-cache.md) |
| Mensageria | Independência entre serviços | Como o catálogo publica sem perder nem inventar avisos | [5](../05-problema-da-chamada-direta/05-problema-da-chamada-direta.md), [6](../06-mensageria-e-kafka/06-mensageria-e-kafka.md) e [7](../07-dual-write-e-outbox/07-dual-write-e-outbox.md) |
| Mensageria | — | A mesma mensagem chegando mais de uma vez | [8](../08-idempotencia/08-idempotencia.md) |
| Mensageria | — | Mensagem que falha sempre, e quando desistir | [9](../09-falhas-retentativas-e-dlt/09-falhas-retentativas-e-dlt.md) |
| Muitos usuários | — | Vender mais ingressos do que o estoque | [10](../10-concorrencia-e-estoque/10-concorrencia-e-estoque.md) |

- - -

O que há de código neste capítulo é a separação dos serviços e dos bancos, e quem a prova é o
`\dt` acima. `TicketApplicationTests` e `TicketOrdersApplicationTests` garantem que os dois
serviços sobem e que cada migration roda no seu próprio banco. `make test-all` roda tudo.

O que levar: o gargalo de um sistema sob carga costuma ser o banco, e a primeira defesa é não
perguntar a ele o que já se sabe (cache). A segunda é não deixar um serviço esperando o outro
(mensageria). As duas trocam simplicidade por velocidade e independência, e o preço é real.

---
Próximo: [Trezentos milissegundos é uma eternidade](../02-cache-leitura-sob-carga/02-cache-leitura-sob-carga.md) · Índice:
[00-indice.md](../00-indice.md)
