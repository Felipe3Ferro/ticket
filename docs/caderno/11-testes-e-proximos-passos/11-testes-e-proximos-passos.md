# O mapa honesto do que não é provado

*Capítulo 11 de 11 · 7 min de leitura · só precisa do Docker aberto*

Nos dez capítulos anteriores eu provei tudo à mão: subindo containers, derrubando o broker,
lendo horários de log, contando linhas no `psql`. Funcionou para aprender. Não funciona para
manter.

Este capítulo é o inventário do que está provado automaticamente, e principalmente do que
**não** está — porque a lacuna de teste deste projeto já cobrou o preço dela uma vez, e vale
saber onde ela mora.

- - -

```bash
make test-all
```

São **57 testes**, 54 no catálogo e 3 no pedidos:

| Classe | Testes | Tipo | Capítulo |
|--------|-------:|------|----------|
| `TipoIngressoControllerTest` | 8 | `@WebMvcTest` | 1 |
| `TipoIngressoServiceTest` | 7 | Unitário (Mockito) | 2, 7 |
| `EventoServiceTest` (catalog) | 6 | Unitário (Mockito) | 2, 7 |
| `EventoControllerTest` | 4 | `@WebMvcTest` | 1 |
| `ValidadorDeTiposTest` | 4 | Unitário, sem Spring | 4 |
| `ChamadaDiretaComErroTest` | 3 | `@SpringBootTest` + Postgres real | 5 |
| `EstoqueConcorrenciaTest` | 3 | `@SpringBootTest` + Postgres real | 10 |
| `CacheConcorrenciaTest` | 5 | `@SpringBootTest` + Postgres e Redis reais | 4 |
| `CacheComErroConcorrenciaTest` | 5 | `@SpringBootTest` + Postgres e Redis reais | 3 |
| `CacheRedisForaDoArTest` | 4 | `@SpringBootTest` + Postgres real, sem Redis | 4 |
| `TicketApplicationTests` | 2 | `@SpringBootTest` | 1 |
| `EventoProducerTest` | 2 | Unitário (Mockito) | 7 |
| `EventoServiceTest` (orders) | 2 | Unitário (Mockito) | 8 |
| `EventoKafkaIntegrationTest` | 1 | Kafka embutido | 6 |
| `TicketOrdersApplicationTests` | 1 | `@SpringBootTest` | 1 |

A forma dessa tabela está certa: a base de unitários com Mockito é a maioria, e o topo com
`@SpringBootTest` é minoria. Isso é a pirâmide funcionando.

```mermaid
flowchart TD
    E["E2E: @SpringBootTest<br/>poucos, lentos, realistas"]
    I["Integração: @WebMvcTest, @DataJpaTest<br/>volume médio"]
    U["Unitários: JUnit + Mockito, sem Spring<br/>a maioria, rápidos"]
    U --> I --> E
```

Mas olhe a coluna **Capítulo**. O 9 não aparece. O cache do 2 só aparece com mock.

E é aí que começa a parte útil deste capítulo, porque cobertura de prova não é cobertura de
linhas. A pergunta que importa não é quantas linhas o teste executa — é se existe um teste que
**quebraria** se a garantia deixasse de valer. Este é o mapa por essa régua:

| Capítulo | Provado? | O que falta |
|----------|----------|-------------|
| 1. Por que esta plataforma existe | **Sim**: controllers com os campos do `ErroResponse`, e os dois contextos subindo | Nada relevante hoje |
| 2 a 4. Cache | **Parcial**: os defeitos de ordem e de Redis fora do ar, e a versão corrigida | Hit e miss, e TTL |
| 5. Chamada direta | **Sim**: pedidos fora do ar e pedidos lento | Nada: é só o problema |
| 6. Kafka | **Sim**: producer e broker embutido | Teste com um Kafka de verdade (Testcontainers) |
| 7. Outbox | **Parcial**: só que o service registra o bilhete | `OutboxPublisher` e `OutboxRelay` inteiros |
| 8. Idempotência | **Parcial**: duplicata e mensagem nova, com mock | O rollback, que exige Postgres real |
| 9. Retentativas e DLT | **Não** | Backoff e DLT |
| 10. Estoque | **Sim**: concorrência com Postgres real | `EstoqueServiceTest` unitário |

Duas linhas dizem "Não", e uma delas já custou caro. A falha de serialização do cache do
capítulo 3 — aquela em que **todo hit respondia 500** — viveu exatamente ali. Os testes do
service usam mock e nunca tocam no Redis, então quando o cache parou de funcionar por completo,
nada quebrou. A suíte seguiu verde. O bug só apareceu quando alguém chamou o mesmo endpoint
duas vezes seguidas à mão.

É o melhor argumento que eu conheço contra confiar em percentual de cobertura: aquele código
estava coberto. Só não estava provado.

## Por que a concorrência não se testa com mock

O bug do capítulo 10 não está no Java. Está no comportamento do PostgreSQL — o `SELECT` que não
trava, o lock da linha, o `WHERE` reavaliado no momento do `UPDATE`. Um `@Mock` do repositório
responde o que o teste mandou:

```
Mock:   thread A ─► mock.findById → 10     thread B ─► mock.findById → 10   (o mock decide)
Banco:  thread A ─► Postgres ┐ o banco decide quem espera
        thread B ─► Postgres ┘ e o que cada um enxerga
```

Com mock, o teste da versão ingênua **passaria**, porque o mock nunca cria disputa. A divisão
saudável é mock para a lógica do Java (os ramos de `reservarAtomico`) e banco real para a
disputa. Hoje só a segunda metade existe.

## Quatro armadilhas que apareceram, e o que ensinam

Nenhuma dessas eu descobri lendo documentação. Todas apareceram rodando.

Um `ERROR: ERRO CRÍTICO ... Kafka não recebeu` no log dos testes assusta e é um teste que
**simula** a falha de propósito. `ERROR` em log de teste nem sempre é problema.

O `[LAB]` desaparecendo do terminal é o Gradle escondendo o `System.out` dos testes. O `-i`
resolve, mas o certo é pôr os números na asserção, com `.as(...)`, para que a informação viva
na falha do teste e não num `println`.

`ERROR` e `WARN` do Kafka no fim da suíte é corrida no desligamento do broker embutido. O
`@DirtiesContext` fecha na hora certa, e é um curativo, não uma cura.

E o cache respondendo 200 e depois 500 é o que já foi dito: só o hit passa pela
desserialização. Todo teste de cache precisa de **duas** chamadas; uma não testa nada.

## Onde o teste ainda é frágil

Os testes com `@SpringBootTest` são **herméticos**: trazem a própria infraestrutura. O
**Testcontainers** (biblioteca que liga containers Docker a partir do teste) sobe um Postgres e
um Redis descartáveis, e joga os dois fora no fim. Precisa do Docker aberto, mas não do
`make infra-up`, e nada é gravado no banco de desenvolvimento.

| Peça | O que faz |
|------|-----------|
| `PostgresDescartavel` / `RedisDescartavel` | Dizem qual container subir |
| `@ServiceConnection` | Faz o Spring se conectar nele, e não no do `application.yml` |
| `@Import(...)` no teste | Liga o container naquele teste. **Teste novo sem isso usa o banco local** |

O Kafka continua sendo o embutido (`@EmbeddedKafka`).

## Onde estamos

```mermaid
flowchart LR
    subgraph JA["Já existe e foi estudado"]
        A["Catálogo + cache"] --> B["Outbox → Kafka"] --> C["Consumer idempotente + DLT"] --> D["Estoque atômico<br/>(só no teste)"]
    end
    subgraph PROX["Próximo"]
        E["Pedido no orders"] --> F["Saga de reserva"] --> G["Métricas e carga"]
    end
    D --> E
```

| Já existe | Ainda não existe |
|-----------|------------------|
| CRUD de eventos e ingressos com cache | Endpoint de reserva e de pedido |
| Publicação confiável (Outbox) | O pedidos **publicar** (precisa de Outbox próprio) |
| Consumer idempotente com retentativa e DLT | O catálogo **consumir** a resposta do pedidos |
| Reserva de estoque correta, no teste | Devolução de estoque por expiração |
| | Métricas, dashboard e teste de carga |

E as pontas soltas que cada capítulo deixou, juntas num lugar só. No **cache**: o *stampede* e
as métricas. No **Outbox**:
limpeza de bilhetes antigos, relay rodando em várias réplicas (`SKIP LOCKED`), e o
`max.block.ms` que faz um ciclo durar 60 s em vez de 1 s na falha. No **Kafka**: `acks` e
idempotência do producer não configurados, e três dos quatro tópicos sem consumidor. No
**estoque**: trocar a versão do cache ao reservar, e a reserva ainda sem endpoint. Nos **testes**: cache,
outbox, DLT e `EstoqueServiceTest`.

## O próximo passo

A etapa 2 do [roteiro](../../roteiro-proximas-etapas.md): o **pedido** no `ticket-orders`, com
Outbox próprio — porque agora o pedidos precisa publicar, e publicar sem Outbox seria repetir
exatamente o erro do capítulo 7 do outro lado da plataforma. Depois disso, a saga que pede a
reserva ao catálogo, que é o que finalmente liga o estoque do capítulo 10 a um endpoint de
verdade.

---
Anterior: [Vendi 50 ingressos de um estoque de 10](../10-concorrencia-e-estoque/10-concorrencia-e-estoque.md) · Índice:
[00-indice.md](../00-indice.md)
