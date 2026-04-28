# Kafka Cheatsheet

Referência rápida de **comandos** do Apache Kafka, com exemplos alinhados ao ambiente deste
projeto (`docker-compose.yml`, container `ticket-kafka-1`, imagem `apache/kafka:4.0.2`).

Para entender o que é cada termo (broker, partição, offset, consumer group, lag, ISR...),
veja [`kafka-arquitetura-cluster.md`](kafka-arquitetura-cluster.md) — este arquivo não
repete a teoria.

---

## 0. Pré-requisito: acessar o container

Todos os comandos deste guia rodam dentro do container do broker. Entre nele assim:

```bash
docker exec -it ticket-kafka-1 bash
```

- `docker exec`: executa um comando dentro de um container já em execução.
- `-it`: modo interativo com terminal — necessário aqui porque `bash` é um shell
  interativo, que precisa de um terminal de verdade para funcionar.
- `ticket-kafka-1`: nome real do container (confirme com `docker compose ps` — é o valor
  da coluna `NAME`, diferente do nome do serviço `kafka` usado pelo `docker-compose.yml`).

Depois de rodar isso, o prompt muda e você está literalmente dentro do container. Todos
os exemplos abaixo assumem que você já está dentro dele (ou que você prefixa cada comando
com `docker exec ticket-kafka-1 ...` a partir do seu terminal normal, sem entrar no shell).

Os scripts do Kafka não estão no `PATH` do container — por isso todo comando abaixo usa o
caminho completo `/opt/kafka/bin/`.

---

## 1. Scripts principais

Todos ficam em `/opt/kafka/bin/`.

| Script | Para que serve |
|---|---|
| `kafka-topics.sh` | Criar, listar, descrever e apagar tópicos |
| `kafka-consumer-groups.sh` | Listar e descrever consumer groups; resetar offsets |
| `kafka-console-consumer.sh` | Ler mensagens de um tópico, direto no terminal |
| `kafka-console-producer.sh` | Enviar mensagens para um tópico, direto no terminal |
| `kafka-configs.sh` | Ver e alterar configurações dinâmicas (de tópicos, brokers, etc.) |

---

## 2. Exemplos práticos de comandos

Todos assumem `--bootstrap-server localhost:9092` (endereço do broker de dentro do
container) e caminho completo dos scripts, sem depender de `PATH` configurado.

### Tópicos

```bash
# Listar tópicos existentes
/opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list

# Descrever um tópico (partições, réplicas, líder, ISR)
/opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
  --describe --topic tickethigh.catalog.evento.criado

# Criar um tópico com N partições e replication factor
/opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
  --create --topic novo-topico --partitions 3 --replication-factor 1

# Deletar um tópico (irreversível, apaga todas as mensagens)
/opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
  --delete --topic novo-topico
```

Saída típica do `--describe`:

```
Topic: tickethigh.catalog.evento.criado  TopicId: ...  PartitionCount: 1  ReplicationFactor: 1  Configs: ...
        Topic: tickethigh.catalog.evento.criado  Partition: 0  Leader: 1  Replicas: 1  Isr: 1  Elr: N/A  LastKnownElr: N/A
```

`Leader` = broker que atende leitura/escrita da partição; `Replicas` = brokers com cópia;
`Isr` = subconjunto de `Replicas` sincronizado o suficiente para assumir liderança sem
perda de dados. Neste projeto (1 broker), `replication-factor` maior que 1 causa erro.

### Consumer groups

```bash
# Listar todos os group.id conhecidos pelo cluster
/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --list

# Descrever um grupo: offset atual, offset do log, e lag
/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --describe --group ticket-catalog-group
```

Saída típica:

```
GROUP                 TOPIC                             PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG  CONSUMER-ID  HOST  CLIENT-ID
ticket-catalog-group  tickethigh.catalog.evento.criado  0          22              22              0    -            -     -
```

`LAG` (`LOG-END-OFFSET - CURRENT-OFFSET`) é o indicador chave: alto e crescendo = consumer
lento ou parado. `CONSUMER-ID`/`HOST`/`CLIENT-ID` aparecem como `-` quando não há
consumidor conectado no momento.

**Resetar offset** — exige que o grupo não tenha consumer ativo (pare a aplicação
primeiro); teste com `--dry-run` antes de `--execute`:

```bash
# Para o início (reprocessa tudo) — troque --to-earliest por --to-latest (só mensagens
# novas) ou --to-offset 10 (posição específica) conforme o caso
/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --group ticket-catalog-group --topic tickethigh.catalog.evento.criado \
  --reset-offsets --to-earliest --execute
```

### Console consumer/producer

```bash
# Consumir desde o início (consumidor avulso, não afeta offset de nenhum grupo)
/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado --from-beginning

# Consumir mostrando a key (padrão só mostra o valor)
/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado --from-beginning \
  --property print.key=true --property key.separator=" | "

# Produzir mensagens digitadas no terminal (Ctrl+D para encerrar), sem key
/opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado

# Produzir com key, formato "chave:valor" (ex: evento-1:{"nome":"teste"})
/opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 \
  --topic tickethigh.catalog.evento.criado \
  --property parse.key=true --property key.separator=":"
```

### Configurações dinâmicas

```bash
# Ver configuração atual de um tópico
/opt/kafka/bin/kafka-configs.sh --bootstrap-server localhost:9092 \
  --entity-type topics --entity-name tickethigh.catalog.evento.criado --describe

# Alterar (ex: retenção de mensagens em ms — aqui, 1 hora)
/opt/kafka/bin/kafka-configs.sh --bootstrap-server localhost:9092 \
  --entity-type topics --entity-name tickethigh.catalog.evento.criado \
  --alter --add-config retention.ms=3600000
```

---

*Referência construída e testada contra o container `ticket-kafka-1`
(`apache/kafka:4.0.2`) deste projeto. Ver também
[`arquitetura/kafka.md`](arquitetura/kafka.md) para o funcionamento do Kafka dentro da
aplicação Spring Boot.*
