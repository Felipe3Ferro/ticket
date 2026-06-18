# Onze capítulos, na ordem em que os problemas apareceram

*Índice · 3 min de leitura · monte a bancada daqui antes de abrir o capítulo 1*

Este caderno conta como o TicketHigh foi construído, mas não na ordem em que o código ficou
pronto. Conta na ordem em que os problemas apareceram — porque foi assim que eu entendi cada
um deles, e porque quase todo capítulo começa com algo que o capítulo anterior deixou
quebrado.

Nada aqui é hipotético. Toda saída de terminal que você vai ler neste caderno foi capturada
rodando este projeto nesta máquina, e o texto sempre diz como reproduzir. Quando um capítulo
afirma uma garantia que **nenhum teste automatizado prova**, ele diz isso com essas palavras,
no meio do texto, em vez de deixar a impressão de que está tudo coberto.

Se "bean" ou "singleton" não dizem nada para você, leia antes o
[Spring básico](../spring-basico.md).

## Por que a ordem importa

```mermaid
flowchart TD
    C1["1. Por que esta<br/>plataforma existe"] --> C2["2. Trezentos ms<br/>é uma eternidade"]
    C2 --> C3["3. O evento removido<br/>que continuava no ar"]
    C3 --> C4["4. O leitor atrasado<br/>grava onde ninguém lê"]
    C4 --> C5["5. O pedidos caiu<br/>e não criei o evento"]
    C5 --> C6["6. O tópico que<br/>ninguém lê"]
    C6 --> C7["7. Dual Write<br/>(gravação dupla)"]
    C7 --> C8["8. Duplicate Message<br/>(mensagem duplicada)"]
    C8 --> C9["9. Silent Failure<br/>(falha silenciosa)"]
    C9 --> C10["10. Vendi 50 ingressos<br/>de um estoque de 10"]
    C10 --> C11["11. O mapa honesto<br/>do que não é provado"]
```

O Outbox do capítulo 7 resolve a perda de eventos e, ao resolver, cria duplicatas. As
duplicatas pedem a idempotência do 8. A idempotência garante que repetir é seguro, mas não
diz quantas vezes repetir nem por quanto tempo esperar — isso é o 9. E o 10 mostra que o
mesmo truque que decide duplicata (olhar quantas linhas o comando afetou, em vez de esperar
uma exceção) também resolve um problema que parece não ter relação nenhuma com mensageria.

Ler fora de ordem funciona. Você só perde o fio.

## Antes de começar: a bancada

Todos os laboratórios usam a mesma montagem. Monte uma vez e deixe de pé — o Docker Desktop
precisa estar aberto antes de qualquer coisa.

No VS Code, abra três terminais (**Terminal → New Terminal**, depois o **+**):

| Terminal | Papel | Fica |
|----------|-------|------|
| **T1** | Roda o catálogo (8081) | Ligado o tempo todo |
| **T2** | Roda o pedidos (8082); **é onde se leem os logs do consumer** | Do capítulo 8 em diante |
| **T3** | Comandos de consulta, um de cada vez | Livre para digitar |

No T3, na raiz do projeto:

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

São seis containers; a ordem varia. Depois disso, `make catalog-dev` no T1 (está pronto
quando aparece `Started TicketApplication`) e, quando o capítulo pedir, `make orders-dev` no
T2 (`Started TicketOrdersApplication`).

Este é o comando mais repetido do caderno — criar um evento:

```bash
curl -s -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"Show do Caderno","dataHora":"2030-12-31T20:00:00","local":"Estadio Teste",
       "tiposIngresso":[{"nomeSetor":"Pista","preco":100.00,"quantidadeDisponivel":50}]}'
```

Se preferir o navegador, o mesmo está em `http://localhost:8081/swagger-ui.html`, seção
**Eventos**, `POST /api/v1/eventos`, **Try it out**.

Para desligar: `Ctrl+C` no T1 e no T2, `make infra-down` no T3. Os volumes são mantidos, então
os dados continuam lá na próxima vez.

## Os onze capítulos

Cada capítulo é uma pasta com o texto (`.md`) e a versão visual (`visual.html`, abra no
navegador): pouco texto e uma bolinha percorrendo o fluxo, passo a passo.

| # | Capítulo | Visual | O que você vê acontecer |
|---|----------|--------|-------------------------|
| 1 | [Por que esta plataforma existe](01-ponto-de-partida/01-ponto-de-partida.md) | [▶](01-ponto-de-partida/visual.html) | Os problemas de tempo de resposta, multidão e falha, o cache e a mensageria como resposta, e a tabela `evento` não existindo do outro lado |
| 2 | [Trezentos milissegundos é uma eternidade](02-cache-leitura-sob-carga/02-cache-leitura-sob-carga.md) | [▶](02-cache-leitura-sob-carga/visual.html) | Como o cache funciona, a leitura caindo de 304 ms para 3 ms e a invalidação |
| 3 | [O evento removido que continuava no ar](03-problemas-do-cache/03-problemas-do-cache.md) | [▶](03-problemas-do-cache/visual.html) | Leitura e remoção simultâneas deixando um evento removido no cache, e os outros riscos do cache |
| 4 | [O leitor atrasado grava onde ninguém lê](04-solucoes-do-cache/04-solucoes-do-cache.md) | [▶](04-solucoes-do-cache/visual.html) | A solução ao lado do defeito: chave com versão, cache só depois do commit e leitura sem o Redis |
| 5 | [O pedidos caiu e eu não consegui criar um evento](05-problema-da-chamada-direta/05-problema-da-chamada-direta.md) | [▶](05-problema-da-chamada-direta/visual.html) | A chamada HTTP entre serviços: o evento perdido com o pedidos fora do ar e a espera com ele lento |
| 6 | [O tópico que ninguém lê](06-mensageria-e-kafka/06-mensageria-e-kafka.md) | [▶](06-mensageria-e-kafka/visual.html) | Um tópico nascendo sozinho e a mensagem com o header `mensagem-id` |
| 7 | [Dual Write (gravação dupla)](07-dual-write-e-outbox/07-dual-write-e-outbox.md) | [▶](07-dual-write-e-outbox/visual.html) | O broker no chão, o `201` saindo igual, e o bilhete esperando 1 min 27 s |
| 8 | [Duplicate Message (mensagem duplicada)](08-idempotencia/08-idempotencia.md) | [▶](08-idempotencia/visual.html) | Quatro reentregas forçadas e nenhum reprocessamento |
| 9 | [Silent Failure (falha silenciosa)](09-falhas-retentativas-e-dlt/09-falhas-retentativas-e-dlt.md) | [▶](09-falhas-retentativas-e-dlt/visual.html) | O backoff cronometrado no log e a mensagem chegando à DLT com o motivo |
| 10 | [Vendi 50 ingressos de um estoque de 10](10-concorrencia-e-estoque/10-concorrencia-e-estoque.md) | [▶](10-concorrencia-e-estoque/visual.html) | A conta não fechando, e fechando diferente a cada rodada |
| 11 | [O mapa honesto do que não é provado](11-testes-e-proximos-passos/11-testes-e-proximos-passos.md) | [▶](11-testes-e-proximos-passos/visual.html) | Os 57 testes, e as linhas do mapa onde a prova não existe |

O motor das animações (CSS e JS) é um só, em [`_visual/`](_visual/), compartilhado pelos
capítulos.

---
Relacionados: [`../00-LEIA-PRIMEIRO.md`](../00-LEIA-PRIMEIRO.md) ·
[`../roteiro-proximas-etapas.md`](../roteiro-proximas-etapas.md)
