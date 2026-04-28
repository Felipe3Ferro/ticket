# Kafka — Conceitos e Arquitetura

Este é o documento **único de teoria geral de Kafka**: o que é cada peça, como um cluster
se organiza, como uma mensagem é escrita e replicada, e como a leitura é dividida entre
consumers. Nada aqui depende deste projeto — para ver como o `ticket-catalog` usa Kafka,
veja [`arquitetura/kafka.md`](arquitetura/kafka.md);
para comandos de terminal, [`kafka-cheatsheet.md`](kafka-cheatsheet.md).

Cada seção é curta e vem acompanhada de um diagrama mermaid — o objetivo é visualizar o
mecanismo, não só descrevê-lo. A seção 10 fecha com um exemplo concreto, com dados
fictícios, amarrando tudo.

## Índice

1. [Glossário](#1-glossário)
2. [Broker: a unidade que compõe um cluster](#2-broker-a-unidade-que-compõe-um-cluster)
3. [Coordenação do cluster: o Controller](#3-coordenação-do-cluster-o-controller)
4. [Detecção de falhas: heartbeat](#4-detecção-de-falhas-heartbeat)
5. [Tópico, partição e offset](#5-tópico-partição-e-offset)
6. [Distribuição de partições pelo cluster](#6-distribuição-de-partições-pelo-cluster)
7. [Escrita e replicação](#7-escrita-e-replicação)
8. [Leitura: consumer group](#8-leitura-consumer-group)
9. [Paralelismo (partição) vs. tolerância a falhas (réplica)](#9-paralelismo-partição-vs-tolerância-a-falhas-réplica)
10. [Exemplo completo com dados fictícios](#10-exemplo-completo-com-dados-fictícios)

---

## 1. Glossário

| Termo | O que é |
|---|---|
| **Máquina física** | O hardware real (ou VM) onde um processo roda. |
| **Broker** | Um processo do Kafka, rodando numa máquina. Recebe, grava e entrega mensagens. Um cluster tem um ou mais brokers, cada um com um `broker.id` único. |
| **Controller** | O broker responsável por saber o estado do cluster (quem está vivo, quem é líder de cada partição). |
| **Tópico** | Um nome/categoria de mensagens (ex: `pedidos`). Não guarda dado nenhum sozinho — quem guarda são as partições. |
| **Partição** | Uma fila real (log *append-only*) dentro de um tópico, com numeração de offset própria. Um tópico pode ter várias. |
| **Offset** | A posição de uma mensagem dentro de uma partição específica (0, 1, 2, ... crescendo). |
| **Réplica** | Uma cópia dos dados de uma partição, guardada em um broker. |
| **Réplica líder** | A cópia que **atende leitura e escrita** daquela partição. Só existe 1 líder por partição, a qualquer momento. |
| **Réplica seguidora** | Uma cópia que existe como backup — fica puxando (fetch) os dados do líder e não atende producer/consumer diretamente (por padrão). |
| **Replication factor** | Quantas cópias totais existem de cada partição (líder + seguidoras). |
| **ISR (In-Sync Replicas)** | O subconjunto de réplicas atualizadas o suficiente com o líder para assumir a liderança sem perda de dados. |
| **Producer** | Quem escreve mensagens. Escreve **só na réplica líder** da partição escolhida. |
| **Consumer** | Quem lê mensagens. Lê **só da réplica líder** da partição atribuída (por padrão). |
| **Consumer Group** | Um conjunto nomeado de consumers que dividem entre si a leitura de um tópico. |
| **Coordenador de grupo** | O broker que gerencia a entrada/saída de membros de um consumer group e distribui a atribuição de partições. |

---

## 2. Broker: a unidade que compõe um cluster

Um broker é um **processo** do Kafka — a instância do software que efetivamente recebe,
grava e entrega mensagens. Um cluster é um conjunto de brokers trabalhando juntos,
identificados cada um por um `broker.id` único.

Broker não é sinônimo de "máquina física": é possível rodar mais de um broker na mesma
máquina (portas e diretórios de dados diferentes), embora isso não seja recomendado em
produção — se a máquina cair, todos os brokers dela caem junto, anulando a tolerância a
falhas que múltiplos brokers deveriam oferecer.

```mermaid
flowchart TB
    subgraph Cluster["Cluster Kafka"]
        B1["Broker 1\n(processo, broker.id=1)"]
        B2["Broker 2\n(processo, broker.id=2)"]
        B3["Broker 3\n(processo, broker.id=3)"]
    end
    M1["Máquina física A"] --- B1
    M2["Máquina física B"] --- B2
    M2 -.também poderia rodar aqui\n(não recomendado).-> B3
```

Um cluster com um único broker é válido (comum em desenvolvimento): "o broker" e "o
cluster" são a mesma coisa, mas sem tolerância a falhas.

---

## 3. Coordenação do cluster: o Controller

Um cluster precisa de **um ponto central de decisão** que saiba: quais brokers estão
vivos, quais partições existem, e qual broker é líder de cada uma. Esse papel é o
**controller** — não é um processo à parte, é um dos próprios brokers do cluster, eleito
para acumular essa responsabilidade.

O mecanismo de eleição já mudou de arquitetura ao longo da história do Kafka:

- **ZooKeeper** (modelo legado, até Kafka 3.x): um serviço **externo** ao Kafka (seu
  próprio cluster Apache ZooKeeper) guardava o metadado do cluster e coordenava a eleição
  do controller — exigindo operar dois sistemas distribuídos separados.
- **KRaft** (modelo atual): o próprio Kafka implementa consenso distribuído (baseado no
  algoritmo Raft) entre os brokers, sem depender de nenhum sistema externo. Um subconjunto
  de brokers forma um **quorum de controllers**; o líder desse quorum atua como o
  controller ativo do cluster.

Quem entra nesse quorum **não é decidido pelo Kafka em tempo de execução** — é
configuração explícita, feita por quem sobe o cluster. Cada nó declara, no seu
`server.properties`, a propriedade `controller.quorum.voters`, listando os IDs e endereços
fixos de quem pode votar (ex: `1@broker1:9093,2@broker2:9093`). Essa lista é conhecida por
todos os nós do cluster. Diferente da eleição de **líder de partição** (dinâmica,
automática quando um broker cai), a composição do quorum é estática por definição —
versões recentes (Kafka 3.9+, via KIP-853) permitem mudar essa lista em produção, mas
ainda por ação administrativa explícita, não por decisão automática do Kafka.

```mermaid
flowchart TB
    subgraph Quorum["Quorum de Controllers — só estes votam (KRaft)"]
        direction LR
        CTL["Broker 1\n(líder do quorum = Controller ativo)"]
        CTL2["Broker 2\n(controller votante, standby)"]
    end
    CTL -->|replica o log de metadado| CTL2
    CTL -.->|"replica o mesmo log<br/>(observador, não vota)"| B3["Broker 3 (broker de dados)"]
    CTL -.->|"replica o mesmo log<br/>(observador, não vota)"| B4["Broker 4 (broker de dados)"]
```

O log de metadado (tópico interno `__cluster_metadata`) e o "estado do cluster" (líder de
cada partição, ISR, brokers vivos) **são a mesma coisa** — não são duas transmissões
diferentes. Cada mudança no cluster vira uma entrada nesse log; qualquer broker que replica
esse log e aplica as entradas em ordem chega ao mesmo estado — o mesmo princípio de *event
sourcing*.

Por isso, `Broker 2`, `Broker 3` e `Broker 4` recebem exatamente **o mesmo log replicado**
— a seta cheia e as setas tracejadas no diagrama carregam o mesmo conteúdo. A diferença
real entre eles não é o que recebem, é o que podem fazer com isso:

- **`Broker 2` (dentro do quorum, votante):** replica o log **e** participa da votação
  Raft — uma entrada só é considerada confirmada quando a maioria dos votantes concorda, e
  só um votante pode ser eleito novo controller ativo se o `Broker 1` cair.
- **`Broker 3` e `Broker 4` (fora do quorum, observadores):** replicam o mesmo log de
  forma passiva, só para saber o estado atual do cluster e operar corretamente — nunca
  votam, nunca podem virar controller.

Com 1 único broker, ele mesmo é sempre o controller — não há quorum disputado, mas o
mecanismo conceitual é o mesmo.

---

## 4. Detecção de falhas: heartbeat

O controller não adivinha se um broker caiu — cada broker envia periodicamente um sinal de
**heartbeat** ("estou vivo") para o controller. Se esse sinal para de chegar dentro de um
tempo limite configurado (`session.timeout`), o controller marca aquele broker como morto:
remove-o das listas de ISR das partições em que participava e, se ele era **líder** de
alguma partição, inicia a eleição de um novo líder entre as réplicas restantes do ISR.

```mermaid
sequenceDiagram
    participant B2 as Broker 2 (líder da partição 0)
    participant CTL as Controller
    participant B3 as Broker 3 (ISR)

    loop a cada intervalo configurado
        B2->>CTL: heartbeat ("estou vivo")
    end
    Note over B2,CTL: Broker 2 trava / cai
    CTL->>CTL: não recebe heartbeat dentro do session.timeout
    CTL->>CTL: marca Broker 2 como morto, remove do ISR
    CTL->>B3: elege Broker 3 como novo líder da partição 0
```

Esse padrão — "avisar periodicamente que está vivo, senão é considerado morto" — se repete
em outra camada do Kafka: o heartbeat entre **consumer e coordenador de grupo**, usado para
detectar quando um consumer travou e disparar um rebalanceamento (seção 8).

---

## 5. Tópico, partição e offset

### Tópico vs. partição

Esse é o ponto que mais gera confusão: **tópico** é o nome/categoria; **partição** é onde
a fila física de mensagens realmente existe. O tópico, sozinho, não guarda fila nenhuma —
quem guarda são as partições dentro dele.

Um tópico é um log **append-only**: só se adiciona no fim, nunca se edita ou apaga uma
mensagem já escrita individualmente (ela some apenas por política de retenção). Diferente
de uma fila tradicional, a mensagem **não desaparece** depois de lida — continua no log, o
que permite vários consumers independentes lerem o mesmo tópico, cada um no seu ritmo.

Cada partição é, ela mesma, um log append-only independente. Partições não têm
conhecimento umas das outras — são logs isolados, sem comunicação entre si. Quem sabe
quantas partições um tópico tem e onde cada uma está fisicamente é o controller (metadado
estrutural, não o conteúdo).

Quando se diz "o consumer lê do tópico", é uma forma resumida de falar. Normalmente o
código só declara o tópico — é o Kafka quem decide, nos bastidores, qual partição atribuir
a qual consumer (seção 8). "Ler do tópico" é a visão de alto nível; "ler de uma partição
específica" é o que de fato acontece por baixo.

### Offset

O offset é a **posição numérica de uma mensagem dentro de uma partição específica** —
como o número de uma página em um livro. Começa em zero e cresce a cada mensagem nova
escrita naquela partição. O mesmo número de offset em partições diferentes não tem
nenhuma relação entre si.

### Ordem e chave da mensagem

Dividir um tópico em partições existe para **paralelismo**: partições diferentes podem ser
processadas por consumers diferentes ao mesmo tempo. A consequência direta: o Kafka só
garante ordem **dentro de uma mesma partição**. Não existe garantia de ordem entre
partições diferentes do mesmo tópico.

Por isso a chave da mensagem importa: o particionador padrão calcula
`hash(chave) % número_de_partições`, então a mesma chave sempre cai na mesma partição — é
assim que se garante ordem entre mensagens relacionadas (ex: usar `pedidoId` como chave,
para que todas as mensagens sobre o mesmo pedido caiam sempre na mesma partição). Sem
chave, o Kafka distribui as mensagens entre as partições (round-robin/sticky) sem essa
garantia.

```mermaid
flowchart LR
    Producer(["Producer"])
    subgraph Topico["Tópico (categoria/nome)"]
        direction TB
        P0["Partição 0\n(log real, offset próprio)"]
        P1["Partição 1\n(log real, offset próprio)"]
        P2["Partição 2\n(log real, offset próprio)"]
    end
    Producer -->|com key: hash(chave) % partições| P0
    Producer -.sem key: round-robin.-> P1
    Producer -.sem key: round-robin.-> P2
```

Cada mensagem enviada pelo producer vai para **apenas uma** partição (nunca para todas ao
mesmo tempo).

### Quem decide a partição — producer vs. consumer group

Producer e consumer group decidem partição de formas completamente diferentes: um decide
sozinho, por mensagem; o outro decide em grupo, por rodada de negociação.

**Producer — decisão individual, a cada `send()`:** antes da mensagem sair pela rede, um
componente chamado particionador (`Partitioner`) roda **dentro do próprio processo do
producer** e escolhe a partição usando só o que já tem localmente: quantas partições o
tópico tem (metadado buscado do broker e mantido em cache) e a chave da mensagem, se
houver. Não há negociação com o broker nem com nenhum consumer.

**Consumer group — decisão negociada, a cada rebalanceamento:** um consumer sozinho não
pode simplesmente escolher ler uma partição — isso precisa ser combinado com o grupo todo,
para garantir a regra "uma partição, um consumer por vez" (detalhes na seção 8).

| Aspecto | Producer | Consumer (dentro de um grupo) |
| --- | --- | --- |
| Quem decide | Ele mesmo, sozinho | Um consumer eleito "líder do grupo", temporariamente |
| Quando | A cada `send()`, por mensagem | A cada rebalanceamento (entrada/saída de membro) |
| Precisa negociar com alguém | Não | Sim — via coordenador do broker, que arbitra e distribui |
| Escopo da decisão | Por mensagem (cada uma pode ir a uma partição diferente) | Por partição inteira (vale até o próximo rebalanceamento) |

---

## 6. Distribuição de partições pelo cluster

Partições de um mesmo tópico **não** ficam concentradas num único broker — o controller as
espalha entre brokers diferentes, justamente para distribuir carga pelo cluster. Isso é o
que permite, por exemplo, que consumers de um mesmo grupo leiam partições diferentes de
brokers diferentes ao mesmo tempo.

```mermaid
flowchart TB
    subgraph Topico["Tópico com 3 partições"]
        direction LR
        P0["Partição 0"]
        P1["Partição 1"]
        P2["Partição 2"]
    end
    P0 --- Broker1["Broker 1"]
    P1 --- Broker2["Broker 2"]
    P2 --- Broker3["Broker 3"]
```

Cada réplica de uma mesma partição vai para um broker diferente do original — nunca duas
cópias da mesma partição no mesmo broker (isso anularia o propósito da réplica).

---

## 7. Escrita e replicação

### Replication factor, líder e ISR

Replication factor é **quantas cópias** de cada partição o Kafka mantém, espalhadas em
brokers diferentes, para tolerar a queda de um broker sem perder dados. Um replication
factor de 3 mantém 3 cópias da mesma partição em 3 brokers diferentes.

De cada conjunto de réplicas, uma é eleita **líder** (recebe todas as leituras e escritas
daquela partição); as demais são **seguidoras**, copiando os dados do líder. O **ISR** é o
subconjunto de réplicas atualizadas o suficiente com o líder — se o líder cair, apenas uma
réplica do ISR pode assumir sem risco de perda de dados.

Com 1 único broker, o replication factor efetivo é sempre `1`: não há réplica para manter
em sincronia, então o ISR não tem efeito prático — mas é essencial em qualquer cluster
com mais de um broker.

### O producer fala só com o líder

Com réplicas em vários brokers, uma dúvida comum é se o producer escreve em todos eles.
Não — o producer **só escreve no broker líder** daquela partição; replicar para os outros
brokers é um processo **separado**, conduzido pelos próprios seguidores.

```mermaid
sequenceDiagram
    participant Producer
    participant Lider as Broker 1 (líder da partição 0)
    participant Seguidor as Broker 2 (seguidor, ISR)

    Producer->>Lider: pergunta metadado — quem é o líder da partição 0?
    Lider-->>Producer: eu sou (Broker 1)
    Producer->>Lider: escreve mensagem (só no líder)
    Lider->>Lider: grava no log local
    Seguidor->>Lider: fetch (o seguidor puxa a réplica, o líder não empurra)
    Lider-->>Seguidor: envia os dados novos
    Seguidor->>Seguidor: grava a cópia localmente
    Lider-->>Producer: confirma (acks=all: só depois do ISR replicar)
```

Passo a passo:

1. Producer pergunta a qualquer broker "quem é o líder da partição 0?" — metadado já
   propagado pelo controller (seção 3).
2. Producer conecta direto no líder e manda a mensagem só para ele.
3. O líder grava no próprio log.
4. Os seguidores puxam (fetch) a réplica do líder continuamente — o mesmo mecanismo de
   `poll()` que um consumer usa, só que broker puxando de broker.
5. Só depois que réplicas suficientes do ISR confirmarem a cópia (conforme o `acks`
   configurado), o líder devolve sucesso ao producer.

---

## 8. Leitura: consumer group

Consumer é quem lê; producer é quem escreve — papéis opostos, nunca a mesma coisa. Um
consumer group é um **conjunto nomeado de consumers que dividem o trabalho de ler um
tópico**. O nome do grupo (`group.id`) é definido pela **aplicação cliente**, não pelo
Kafka — é uma string arbitrária; o Kafka aceita qualquer uma e passa a rastrear,
separadamente, o progresso de leitura (offset) de cada grupo distinto. Esse progresso fica
no tópico interno `__consumer_offsets`.

### Exclusividade por partição

Dentro de um mesmo grupo, cada partição só pode ser lida por **um** consumer por vez — é
isso que permite paralelismo controlado sem duplicar processamento. Consequência: o número
de partições é o teto de paralelismo de um grupo. Com 1 partição, não importa se há 5
consumers no grupo — só 1 recebe mensagens; os outros 4 ficam ociosos.

```mermaid
flowchart LR
    P0["Partição 0"]
    subgraph Grupo["Consumer Group A"]
        C1["Consumer 1"]
        C2["Consumer 2"]
    end
    P0 -->|atribuída a| C1
    P0 -.->|C2 NÃO pode ler\na mesma partição\nao mesmo tempo| C2
```

### Grupos diferentes são independentes

Cada grupo mantém seu próprio offset por partição, então múltiplos grupos podem ler a
mesma partição, cada um no seu próprio ritmo, sem interferir um no outro. A regra de
exclusividade vale **dentro** de um grupo, não entre grupos.

```mermaid
flowchart LR
    P0["Partição 0\ntópico pedidos\n(mensagens: msg0 ... msg22)"]

    subgraph GrupoA["Consumer Group: faturamento"]
        CA["Consumer"]
        OA["offset salvo = 22\n(já leu tudo)"]
    end

    subgraph GrupoB["Consumer Group: notificacao"]
        CB["Consumer"]
        OB["offset salvo = 5\n(lag de 17)"]
    end

    P0 -->|lê a partição inteira| CA
    P0 -->|lê a mesma partição inteira| CB
    CA -.->|atualiza| OA
    CB -.->|atualiza| OB
```

- Os dois grupos leem a **mesma** partição física — não existe cópia da mensagem por
  grupo, é a mesma sequência de bytes no disco.
- Cada grupo tem sua própria linha em `__consumer_offsets`, então o progresso de um não
  afeta o do outro.

### Tópico vs. consumer group

- **Tópico**: é o **conteúdo em si** — onde as mensagens ficam armazenadas, de forma
  compartilhada e permanente (até expirarem por retenção). Existe independentemente de
  quem está lendo.
- **Consumer group**: é um **marcador de leitura** — representa até onde um conjunto
  específico de leitores já avançou. Não armazena mensagem nenhuma, só a posição.

Apagar ou resetar um consumer group não afeta o tópico nem as mensagens nele. E ter várias
mensagens em um tópico não significa que qualquer grupo específico já as tenha lido — isso
depende exclusivamente do offset daquele grupo. O indicador chave é o **lag**
(`último offset da partição − offset do grupo`): alto e crescendo = consumer lento ou parado.

### Rebalanceamento: como as partições são atribuídas

Essa negociação acontece toda vez que um consumer sobe pela primeira vez, ou toda vez que a
composição do grupo muda (alguém entra, sai ou trava) — um evento chamado
**rebalanceamento**. Etapas, com as mensagens de log típicas do cliente Java:

1. `Discovered group coordinator <broker>` — o consumer descobre qual broker atua como
   coordenador daquele `group.id`.
2. `(Re-)joining group` — o consumer avisa o coordenador que quer entrar no grupo.
3. `Successfully joined group with generation Generation{..., protocol='range'}` — o
   coordenador aceita, e um dos consumers é eleito **líder do grupo** (papel diferente de
   "líder de partição" — é só um consumer escolhido para calcular a distribuição).
   `protocol='range'` é o nome da estratégia de atribuição em uso.
4. O consumer eleito líder — não o broker, não o coordenador — roda localmente o algoritmo
   da estratégia (`range`, round-robin ou sticky), usando a lista de partições e a de
   membros ativos naquele momento, e decide quais partições vão para qual consumer.
5. `Finished assignment for group at generation N: {...=Assignment(partitions=[...])}` — o
   líder termina o cálculo e devolve o resultado ao coordenador.
6. `Successfully synced group` — o coordenador redistribui a decisão para todos os membros.
7. `Adding newly assigned partitions: [...]` — cada consumer recebe sua parte e passa a ler
   daquelas partições, até o próximo rebalanceamento.

Quando um **consumer** (não um broker) cai, o que acontece é esse mesmo rebalanceamento: as
partições que estavam com ele são redistribuídas para os que sobraram no grupo, detectado
via o mesmo mecanismo de heartbeat da seção 4, só que entre consumer e coordenador.

```mermaid
flowchart TB
    subgraph Antes["Antes: Consumer 2 para de responder"]
        direction LR
        PA["Partição 0"] --> CA1["Consumer 1"]
        PB["Partição 1"] --> CA2["Consumer 2 (parou)"]
    end
    subgraph Depois["Depois: rebalanceamento"]
        direction LR
        PA2["Partição 0"] --> CD1["Consumer 1"]
        PB2["Partição 1"] -->|reatribuída| CD1
    end
    Antes -.rebalanceamento.-> Depois
```

Não confunda com a eleição de líder de partição da seção 4 — são dois mecanismos de "algo
caiu, redistribua o trabalho" em camadas diferentes (consumer/grupo vs. broker/cluster).

---

## 9. Paralelismo (partição) vs. tolerância a falhas (réplica)

É fácil misturar os dois conceitos: **partições** existem para paralelismo/escala (mais
partições = mais consumers de um grupo processando ao mesmo tempo); **replication factor**
existe para tolerância a falhas (cópias da mesma partição em brokers diferentes, com líder
e seguidores, como visto na seção 7). São mecanismos independentes — um resolve "processar
mais rápido", o outro resolve "não perder dado se um broker cair".

```mermaid
flowchart LR
    subgraph Particao0["Partição 0 (replication factor = 2)"]
        L0["Broker 1: réplica líder"]
        R0["Broker 2: réplica seguidora (ISR)"]
    end
    L0 -->|copia dados| R0
```

---

## 10. Exemplo completo com dados fictícios

Um cenário concreto único, para fixar tudo o que foi visto: leia o cenário primeiro e só
depois olhe os diagramas.

**O cenário:**

- **3 máquinas físicas**, cada uma rodando **exatamente 1 broker** (Broker 1, 2 e 3).
- **2 tópicos**: `pedidos` (2 partições) e `pagamentos` (2 partições).
- **Replication factor = 2** nos dois — cada partição tem 1 réplica líder + 1 seguidora,
  em brokers diferentes.

### 10.1 Onde cada partição mora

```mermaid
flowchart LR
    subgraph MaquinaA["Máquina física A"]
        subgraph Broker1["Broker 1"]
            direction TB
            A1["pedidos<br/>Partição 0<br/><b>LÍDER</b>"]
            A2["pagamentos<br/>Partição 1<br/>seguidora"]
        end
    end

    subgraph MaquinaB["Máquina física B"]
        subgraph Broker2["Broker 2"]
            direction TB
            B1["pedidos<br/>Partição 1<br/><b>LÍDER</b>"]
            B2["pagamentos<br/>Partição 0<br/><b>LÍDER</b>"]
            B3["pedidos<br/>Partição 0<br/>seguidora"]
        end
    end

    subgraph MaquinaC["Máquina física C"]
        subgraph Broker3["Broker 3"]
            direction TB
            C1["pagamentos<br/>Partição 1<br/><b>LÍDER</b>"]
            C2["pedidos<br/>Partição 1<br/>seguidora"]
            C3["pagamentos<br/>Partição 0<br/>seguidora"]
        end
    end
```

- **Broker 1** guarda 2 partições: é **líder** de `pedidos-0` e **seguidor** de
  `pagamentos-1` (cuja liderança está no Broker 3).
- **Broker 2** guarda 3 partições: é **líder** de duas ao mesmo tempo (`pedidos-1` e
  `pagamentos-0`) e **seguidor** de `pedidos-0` (liderança no Broker 1).
- **Broker 3** guarda 3 partições: é **líder** de `pagamentos-1` e **seguidor** de
  `pedidos-1` e `pagamentos-0` (ambas lideradas pelo Broker 2).

### 10.2 As mesmas partições, com dados dentro

| Tópico | Partição | Broker líder | Mensagens (offset → conteúdo) |
|---|---|---|---|
| `pedidos` | 0 | Broker 1 | offset 0: `{pedidoId: 101, status: "criado"}` · offset 1: `{pedidoId: 102, status: "criado"}` |
| `pedidos` | 1 | Broker 2 | offset 0: `{pedidoId: 201, status: "criado"}` |
| `pagamentos` | 0 | Broker 2 | offset 0: `{pedidoId: 101, valor: 150.00}` |
| `pagamentos` | 1 | Broker 3 | offset 0: `{pedidoId: 201, valor: 80.00}` |

Cada linha é **uma partição de verdade**, com seu próprio log e sua própria numeração de
offset — os offsets de `pedidos-0` (0, 1) não têm relação com os de `pedidos-1`, que
começam do zero de forma independente.

### 10.3 Réplica: a cópia segue o líder, partição a partição

São quatro relações de réplica **independentes entre si**, cada uma com seu líder e seu
seguidor:

| Partição | Líder (origem) | Seguidor (cópia) |
|---|---|---|
| `pedidos-0` | Broker 1 | Broker 2 |
| `pedidos-1` | Broker 2 | Broker 3 |
| `pagamentos-0` | Broker 2 | Broker 3 |
| `pagamentos-1` | Broker 3 | Broker 1 |

### 10.4 Quem fala com quem — sempre com o líder

```mermaid
flowchart TB
    Producer(["Producer"])
    ConsumerA["Consumer A<br/>(lê pedidos-0)"]
    ConsumerB["Consumer B<br/>(lê pedidos-1)"]
    ConsumerC["Consumer C<br/>(lê pagamentos-0)"]
    ConsumerD["Consumer D<br/>(lê pagamentos-1)"]

    Producer -->|escreve pedido 101| B1["Broker 1<br/>(líder pedidos-0)"]
    Producer -->|escreve pedido 201| B2["Broker 2<br/>(líder pedidos-1)"]
    Producer -->|escreve pagamento do 101| B2b["Broker 2<br/>(líder pagamentos-0)"]
    Producer -->|escreve pagamento do 201| B3["Broker 3<br/>(líder pagamentos-1)"]

    ConsumerA -->|lê| B1
    ConsumerB -->|lê| B2
    ConsumerC -->|lê| B2b
    ConsumerD -->|lê| B3
```

O producer manda cada mensagem só para o broker que é líder da partição escolhida (nunca
para um seguidor). Cada consumer lê só do líder da partição que recebeu — ele descobre
quem é o líder pelo metadado do cluster e conecta lá.

### 10.5 Se um broker cair, a réplica assume

Se o **Broker 1** cair, `pedidos-0` perde o líder. Quem tinha a cópia seguidora (o Broker 2,
pela tabela 10.3) é promovido a novo líder:

```mermaid
sequenceDiagram
    participant Producer
    participant B1 as Broker 1 (líder pedidos-0)
    participant B2 as Broker 2 (seguidor pedidos-0)
    participant ConsumerA as Consumer A

    Producer->>B1: escreve pedido 103
    ConsumerA->>B1: lê pedidos-0
    Note over B1: Broker 1 cai
    B2->>B2: promovido a líder de pedidos-0
    Producer->>B2: próximas escritas vão pra cá
    ConsumerA->>B2: próximas leituras vêm daqui
```

Os **dados não somem** — o Broker 2 já tinha a cópia inteira; só passou a atender
leitura/escrita a partir da promoção.

### 10.6 Perguntas comuns respondidas com o exemplo

- **Pode ter partições do mesmo tópico em brokers diferentes?** Sim — `pedidos-0` está no
  Broker 1 e `pedidos-1` no Broker 2.
- **Um broker pode ter mais de uma partição líder?** Sim — o Broker 2 é líder de
  `pedidos-1` **e** de `pagamentos-0` ao mesmo tempo.
- **Pode ter partições de tópicos diferentes no mesmo broker?** Sim — o Broker 1 tem uma
  partição de `pedidos` (líder) e uma de `pagamentos` (seguidora).
- **Existe 1 líder por tópico?** Não — existe 1 líder **por partição**. Um tópico com 2
  partições tem 2 decisões de liderança separadas, que podem cair no mesmo broker ou em
  brokers diferentes.
