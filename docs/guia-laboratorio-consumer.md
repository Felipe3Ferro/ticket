# Laboratório: ver o consumer funcionando e falhando

Passo a passo para **provocar e observar** quatro situações: caminho feliz, mensagem
duplicada, falha com DLT (Dead Letter Topic, tópico que guarda as mensagens que não puderam
ser processadas) e reprocessamento. Não precisa saber nada de antemão: siga na ordem.
O funcionamento por dentro está em
[`arquitetura/ticket-orders/consumer.md`](arquitetura/ticket-orders/consumer.md).

```mermaid
flowchart LR
    S["POST /eventos<br/>(Swagger :8081)"] --> O["outbox_eventos"]
    O -->|OutboxRelay| K["Kafka<br/>evento.criado"]
    K -->|ticket-orders-group| C["ticket-orders :8082"]
    C -->|ok| M[("mensagens_processadas")]
    C -->|falhou 5x| D["evento.criado.DLT"]
```

## 0. Preparação (faça uma vez)

**Antes de começar:** o Docker Desktop precisa estar aberto.

### 0.1 Abra 4 terminais no VS Code

Menu **Terminal → New Terminal**. Para criar os outros, clique no **+** no canto do painel
do terminal. Chame-os de T1, T2, T3 e T4, nesta ordem.

| Terminal | Papel | Fica |
|---|---|---|
| T1 | Roda o catálogo (porta 8081) | Ligado o tempo todo |
| T2 | Roda o orders (porta 8082). **É onde você lê os logs** | Ligado o tempo todo |
| T3 | Comandos de consulta, um de cada vez | Livre para digitar |
| T4 | Lê a DLT | **Só usado no cenário 3** |

### 0.2 Suba a infraestrutura

No **T3**, na pasta raiz do projeto (`ticket`):

```bash
make infra-up
```

Espere uns 15 segundos e confira:

```bash
docker ps --format '{{.Names}}'
```

Devem aparecer `ticket-kafka-1`, `ticket-postgres-1`, `ticket-postgres-orders-1`,
`ticket-redis-catalog-1`, `ticket-prometheus-1` e `ticket-grafana-1`.

### 0.3 Suba os dois serviços

- **T1:** `make catalog-dev`. Está pronto quando aparece `Started TicketApplication`.
- **T2:** `make orders-dev`. Está pronto quando aparece `Started TicketOrdersApplication`
  e uma linha com `partitions assigned`.

Antes de subir o T2, confira que `SIMULAR_FALHA` é `false` em
[`EventoService.java`](../ticket-orders/src/main/java/br/ferro/ticket/orders/app/service/EventoService.java).

### 0.4 Comandos de consulta (rode só quando o cenário mandar)

Cada um roda e termina. São sempre no **T3**.

**C1: a outbox do catálogo**
```bash
docker exec ticket-postgres-1 psql -U myuser -d ticketdb \
  -c "select id, criado_em, enviado_em from outbox_eventos order by criado_em desc limit 3;"
```

**C2: IDs que o orders já processou**
```bash
docker exec ticket-postgres-orders-1 psql -U myuser -d ordersdb \
  -c "select * from mensagens_processadas order by processado_em desc limit 3;"
```

**C3: posição do grupo** (colunas CURRENT-OFFSET, LOG-END-OFFSET e LAG)
```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group ticket-orders-group
```

**C4: mensagens do tópico, com headers**
```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic tickethigh.catalog.evento.criado \
  --from-beginning --property print.headers=true --timeout-ms 5000
```

**R: devolver o ponteiro do grupo ao início** (o T2 precisa estar parado)
```bash
docker exec ticket-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --group ticket-orders-group \
  --topic tickethigh.catalog.evento.criado --reset-offsets --to-earliest --execute
```

### 0.5 Como criar um evento (usado nos cenários 1 e 3)

1. Abra no navegador `http://localhost:8081/swagger-ui.html`.
2. Na seção **Eventos**, clique em **POST /api/v1/eventos** para expandir.
3. Clique em **Try it out**.
4. Apague o texto da caixa **Request body** e cole:
   ```json
   {
     "nome": "Show do Laboratório",
     "descricao": "Evento para testar o consumer",
     "dataHora": "2030-12-31T20:00:00",
     "local": "Estádio Teste",
     "tiposIngresso": [
       { "nomeSetor": "Pista", "preco": 100.00, "quantidadeDisponivel": 50 }
     ]
   }
   ```
5. Clique em **Execute**.
6. Mais abaixo, em **Server response**, o código deve ser **201**. O corpo traz o `id` do
   evento (ele **não** é o `mensagem-id` da outbox; são ids diferentes).

## 1. Caminho feliz

**Objetivo:** ver uma mensagem sair do catálogo e ser processada pelo orders.

1. Crie um evento (passo 0.5).
2. No **T3**, rode **C1**. Deve haver uma linha nova; a coluna `enviado_em` já preenchida
   (o relay publica em cerca de 1 segundo):
   ```
                    id                  |       criado_em        |       enviado_em
   -------------------------------------+------------------------+------------------------
    7f3a1c9e-....                       | 2026-10-28 18:20:01.12 | 2026-10-28 18:20:02.30
   ```
   Se `enviado_em` estiver vazio, espere 2 segundos e rode de novo.
3. No **T3**, rode **C4**. A última mensagem tem o header `mensagem-id:` com **o mesmo id**
   do passo 2, seguido do JSON do evento. Depois de 5 segundos o comando termina com
   `ERROR ... TimeoutException` e `Processed a total of N messages`: **é normal**, é só o
   `--timeout-ms` encerrando o comando.
4. Olhe o **T2**. Devem aparecer duas linhas:
   ```
   Recebi a mensagem 7f3a1c9e-....
   Mensagem 7f3a1c9e-.... processada: {"id":...}
   ```
5. No **T3**, rode **C2**. Deve haver uma linha com o mesmo id.
6. No **T3**, rode **C3**. A coluna **LAG** deve ser `0`: o orders leu tudo.

**Se algo não bater:** se o passo 4 não mostrar nada, o orders não está recebendo. Confira
no T2 se há a linha `partitions assigned` e se o T1 não mostra erro.

## 2. Duplicata: o mesmo ID chega duas vezes

**Objetivo:** provar que receber a mesma mensagem de novo não a processa de novo. Isso
simula o orders ter caído depois de gravar no banco e antes de avisar o Kafka.

1. No **T2**, aperte `Ctrl+C` para parar o orders.
2. No **T3**, rode **R**. A saída lista as partições com `NEW-OFFSET 0`. Se aparecer o erro
   `... is not empty`, o orders ainda está rodando: espere o T2 parar de vez.
3. No **T2**, suba o orders de novo: `make orders-dev`.
4. Olhe o **T2**. Para cada mensagem antiga, aparece:
   ```
   Recebi a mensagem 7f3a1c9e-....
   Mensagem 7f3a1c9e-.... já foi processada: descartando como duplicata
   ```
5. No **T3**, rode **C2**. Nenhuma linha nova: continua um registro por id.

## 3. Falha: retentativas e DLT

**Objetivo:** ver uma mensagem que sempre falha ser tentada 5 vezes, com espera crescente, e
acabar guardada na DLT sem travar as outras.

### 3.1 Ligue a falha

1. No **T2**, aperte `Ctrl+C` para parar o orders.
2. Abra [`EventoService.java`](../ticket-orders/src/main/java/br/ferro/ticket/orders/app/service/EventoService.java)
   e troque a linha
   `private static final boolean SIMULAR_FALHA = false;` por `... = true;`. Salve.
3. No **T2**: `make orders-dev`.

### 3.2 Deixe a DLT aberta

No **T4**:
```bash
docker exec -it ticket-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic tickethigh.catalog.evento.criado.DLT \
  --from-beginning --property print.headers=true
```
Esse comando **fica rodando**, esperando. Um aviso sobre o tópico não existir é normal: ele
ainda será criado.

### 3.3 Provoque a falha

1. Crie um evento (passo 0.5).
2. Olhe o **T2** por uns **15 segundos**. A linha `Recebi a mensagem <id>` aparece 5
   vezes, sempre com o **mesmo id**. Veja o horário de cada log: os intervalos são de
   aproximadamente 1 s, 2 s, 4 s e 8 s. Dependendo do nível de log, o Spring também
   imprime a exceção `Falha simulada ao processar a mensagem <id>`.
3. Olhe o **T4**. A mensagem chega, com os headers (entre eles
   `kafka_dlt-exception-message`, `kafka_dlt-original-topic` e `kafka_dlt-original-offset`)
   e o JSON do evento.
4. No **T3**, rode **C2**. O id dessa mensagem **não aparece**: a transação foi desfeita a
   cada tentativa.
5. No **T3**, rode **C3**. **LAG = 0**: a mensagem saiu da fila principal.
6. Prove que a fila não travou: crie **outro** evento. Ele também passa pelas 5 tentativas e
   vai à DLT, mas o orders segue vivo e lendo.

## 4. Reprocessar depois de corrigir

**Objetivo:** corrigido o erro, processar o que ficou para trás. A DLT só **guarda**; nada
a lê sozinho. Aqui você faz o reprocessamento na mão.

1. No **T4**, aperte `Ctrl+C` (não precisa mais da DLT).
2. No **T2**, aperte `Ctrl+C` para parar o orders.
3. No `EventoService.java`, volte para `SIMULAR_FALHA = false` e salve.
4. No **T3**, rode **R**.
5. No **T2**: `make orders-dev`.
6. Olhe o **T2**. Para as mensagens que já tinham dado certo (cenários 1 e 2) aparece
   `descartando como duplicata`. Para as que falharam no cenário 3 aparece
   `Mensagem <id> processada`.
7. No **T3**, rode **C2**. Os ids que falharam agora estão lá.

É a idempotência trabalhando: só é processado o que nunca foi concluído.

## Resumo

| Cenário | Prova que... |
|---|---|
| 1. Caminho feliz | O fluxo catálogo → Kafka → orders funciona de ponta a ponta |
| 2. Duplicata | Entrega repetida não duplica o processamento |
| 3. Falha | A mensagem com erro não se perde nem trava as outras |
| 4. Reprocessar | Corrigido o erro, só o que faltava é processado |

**Ao terminar:** `SIMULAR_FALHA` deve estar `false`. Nunca commite com `true`. Para desligar
tudo, `Ctrl+C` no T1 e no T2 e `make infra-down` no T3.

---
Relacionados: [`arquitetura/ticket-orders/consumer.md`](arquitetura/ticket-orders/consumer.md) ·
[`problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md`](problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md) ·
[`kafka-cheatsheet.md`](kafka-cheatsheet.md)
