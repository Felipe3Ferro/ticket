# Caderno de estudo: da primeira linha ao estoque

A história do TicketHigh contada como um aluno que foi descobrindo **um problema por vez**.
Cada capítulo segue sempre a mesma ordem: você **roda** alguma coisa, **vê** o que acontece
na tela, e só então lê por que aconteceu.

Nada aqui é hipotético. Toda saída mostrada neste caderno foi capturada rodando o projeto
nesta máquina, e você deve conseguir reproduzir a mesma coisa.

## Como ler

Os capítulos são curtos (5 a 10 minutos) e devem ser lidos **em ordem**: cada um nasce de um
problema que o anterior deixou em aberto.

| Marca no texto | O que é |
|----------------|---------|
| **Faça acontecer** | Comandos para você rodar. A saída logo abaixo é a saída real |
| **O código** | Arquivo e método reais, com o caminho clicável. Abra junto |
| `# →` dentro da saída | Anotação deste caderno apontando o que olhar |
| `// [caderno]` no código | Comentário deste caderno. Os outros já estão no arquivo |
| **Como provamos** | O teste automatizado que garante aquilo — ou a **lacuna**, se não existe |

## A bancada

Todos os laboratórios usam a mesma montagem. Monte uma vez e deixe de pé.

**Antes de tudo:** o Docker Desktop precisa estar aberto.

### Três terminais

No VS Code: **Terminal → New Terminal**, e o **+** para os outros.

| Terminal | Papel | Fica |
|----------|-------|------|
| **T1** | Roda o catálogo (8081) | Ligado o tempo todo |
| **T2** | Roda o pedidos (8082). **É onde se leem os logs do consumer** | Do capítulo 5 em diante |
| **T3** | Comandos de consulta, um de cada vez | Livre para digitar |

### Subir

No **T3**, na raiz do projeto:

```bash
make infra-up
docker ps --format '{{.Names}}'
```

```
ticket-grafana-1
ticket-postgres-orders-1
ticket-postgres-1
ticket-redis-catalog-1
ticket-prometheus-1
ticket-kafka-1
```

São seis. A ordem varia.

Depois: `make catalog-dev` no **T1** (pronto em `Started TicketApplication`) e, quando o
capítulo pedir, `make orders-dev` no **T2** (pronto em `Started TicketOrdersApplication`).

### Criar um evento (usado em quase todo capítulo)

No **T3**. É o comando mais repetido do caderno:

```bash
curl -s -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"Show do Caderno","dataHora":"2030-12-31T20:00:00","local":"Estadio Teste",
       "tiposIngresso":[{"nomeSetor":"Pista","preco":100.00,"quantidadeDisponivel":50}]}'
```

Pelo navegador, o mesmo está em `http://localhost:8081/swagger-ui.html` (seção **Eventos**,
`POST /api/v1/eventos`, **Try it out**).

### Desligar

`Ctrl+C` no T1 e no T2; `make infra-down` no T3 (os volumes são mantidos).

## O fio da história

```mermaid
flowchart TD
    C1["1. Ponto de partida<br/>dois serviços, dois bancos"] --> C2["2. Leitura sob carga<br/>cache (Redis)"]
    C2 --> C3["3. Acoplamento<br/>mensageria (Kafka)"]
    C3 --> C4["4. Dual-write<br/>Outbox Pattern"]
    C4 --> C5["5. Duplicatas<br/>idempotência"]
    C5 --> C6["6. Falhas<br/>retentativas e DLT"]
    C6 --> C7["7. Concorrência<br/>estoque sem overselling"]
    C7 --> C8["8. Testes<br/>e próximos passos"]
```

O Outbox (4) resolve a perda de eventos, mas cria duplicatas; as duplicatas pedem
idempotência (5); a idempotência garante que repetir é seguro, mas não diz quantas vezes
repetir (6). E assim por diante.

## Problema, ideia e onde está no código

| # | Problema | Ideia que resolve | No código |
|---|----------|-------------------|-----------|
| 2 | Milhares de leituras iguais derrubam o banco | Cache-aside com TTL | `CacheConfig`, `@Cacheable`, `@CacheEvict` |
| 3 | Chamar outros serviços acopla e trava | Publicar o fato e seguir | `EventoProducer`, `KafkaTopics` |
| 4 | Gravar no banco e no Kafka: um pode falhar | Gravar só no banco e publicar depois | `OutboxPublisher`, `OutboxRelay` |
| 5 | A entrega repete mensagens | Processar uma vez só | `EventoService.processarEventoCriado`, `registrarSeNova` |
| 6 | Uma mensagem que sempre falha | Tentar com espera e guardar na DLT | `KafkaErrorHandlerConfig` |
| 7 | Vender mais ingressos do que existem | Decisão e ação no mesmo comando | `EstoqueService.reservarAtomico`, `baixarEstoque` |

## Os capítulos

| # | Arquivo | Você vai ver acontecer |
|---|---------|------------------------|
| 1 | [01-ponto-de-partida.md](01-ponto-de-partida.md) | Dois bancos que não se enxergam; o `ErroResponse` saindo de verdade |
| 2 | [02-cache-leitura-sob-carga.md](02-cache-leitura-sob-carga.md) | A mesma leitura caindo de 300 ms para 3 ms, e o Redis sendo invalidado |
| 3 | [03-mensageria-e-kafka.md](03-mensageria-e-kafka.md) | Um tópico nascendo e a mensagem com o header `mensagem-id` |
| 4 | [04-dual-write-e-outbox.md](04-dual-write-e-outbox.md) | O Kafka derrubado, o `201` saindo igual e o bilhete esperando |
| 5 | [05-idempotencia.md](05-idempotencia.md) | Quatro mensagens reentregues e nenhuma processada de novo |
| 6 | [06-falhas-retentativas-e-dlt.md](06-falhas-retentativas-e-dlt.md) | As cinco tentativas com 1, 2, 4 e 8 s, e a mensagem na DLT |
| 7 | [07-concorrencia-e-estoque.md](07-concorrencia-e-estoque.md) | 50 compradores vendendo 50 ingressos de um estoque de 10 |
| 8 | [08-testes-e-proximos-passos.md](08-testes-e-proximos-passos.md) | Os 33 testes rodando e o mapa do que ainda não é provado |

---
Relacionados: [`../00-LEIA-PRIMEIRO.md`](../00-LEIA-PRIMEIRO.md) ·
[`../roteiro-proximas-etapas.md`](../roteiro-proximas-etapas.md)
