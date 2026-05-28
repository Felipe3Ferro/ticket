# 8. Testes e próximos passos

Nos sete capítulos anteriores você provou tudo **à mão**. Este capítulo mostra o que está
provado **automaticamente**, onde a prova ainda não existe, e o que vem depois.

Bancada: a infra precisa estar de pé (`make infra-up`) — parte dos testes usa Postgres e
Kafka de verdade.

## O que eu quero entender
- Que tipo de teste prova cada coisa que aprendi?
- Por que o teste de concorrência precisa do banco de verdade?
- Onde estamos e qual o próximo passo?

## Faça acontecer: rode a suíte inteira

```bash
make test-all
```

São **36 testes**, distribuídos assim:

| Classe | Testes | Tipo | Capítulo |
|--------|-------:|------|----------|
| `TipoIngressoControllerTest` | 8 | `@WebMvcTest` | 1 |
| `TipoIngressoServiceTest` | 7 | Unitário (Mockito) | 2, 4 |
| `EventoServiceTest` (catalog) | 6 | Unitário (Mockito) | 2, 4 |
| `EventoControllerTest` | 4 | `@WebMvcTest` | 1 |
| `EstoqueConcorrenciaTest` | 3 | `@SpringBootTest` + Postgres real | 7 |
| `TicketApplicationTests` | 2 | `@SpringBootTest` | 1 |
| `EventoProducerTest` | 2 | Unitário (Mockito) | 3, 4 |
| `EventoServiceTest` (orders) | 2 | Unitário (Mockito) | 5 |
| `EventoKafkaIntegrationTest` | 1 | Kafka embutido | 3 |
| `TicketOrdersApplicationTests` | 1 | `@SpringBootTest` | 1 |

> **→ O que olhar:** a base (unitários com Mockito) é a maioria, e o topo
> (`@SpringBootTest`) é minoria. Isso é a pirâmide funcionando. Mas repare na **coluna
> Capítulo**: os capítulos 6 e o cache do 2 **não aparecem**.

## A pirâmide de testes

```mermaid
flowchart TD
    E["E2E: @SpringBootTest<br/>poucos, lentos, realistas"]
    I["Integração: @WebMvcTest, @DataJpaTest<br/>volume médio"]
    U["Unitários: JUnit + Mockito, sem Spring<br/>a maioria, rápidos"]
    U --> I --> E
```

Quanto mais acima, mais realista e mais lento. No Spring Boot 4 há três armadilhas de nome,
que valem para qualquer teste novo:

| Use | Não use | Por quê |
|-----|---------|---------|
| `@MockitoBean` | `@MockBean` | Deprecated no Spring Boot 4 |
| `tools.jackson.databind` | `com.fasterxml.jackson` | Jackson 3 substituiu o 2 |
| `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest` | `...boot.test.autoconfigure.web.servlet.WebMvcTest` | O pacote mudou |

## O mapa da prova

O teste é a prova de que o módulo funciona sem precisar testar à mão. Este é o mapa honesto:

| Capítulo | Prova automatizada? | O que falta |
|----------|---------------------|-------------|
| 1. Ponto de partida | **Sim**: controllers (com os campos do `ErroResponse`) e contexto | Nada relevante hoje |
| 2. Cache | **Não** | Hit, miss e `@CacheEvict` com Redis real |
| 3. Kafka | **Sim**: producer e broker embutido | Teste hermético (Testcontainers) |
| 4. Outbox | **Parcial**: só que o service registra o bilhete | `OutboxPublisher` e `OutboxRelay` |
| 5. Idempotência | **Parcial**: duplicata e mensagem nova (mock) | O rollback, com Postgres real |
| 6. Retentativas e DLT | **Não** | Backoff e DLT |
| 7. Estoque | **Sim**: concorrência com Postgres real | `EstoqueServiceTest` unitário |

Cobertura de prova **não é** cobertura de linhas: o que importa é se existe um teste que
quebraria se a garantia deixasse de valer.

E a lacuna cobra o preço. A falha de serialização do cache descrita no capítulo 2 — em que
todo *hit* respondia 500 — existiu justamente onde a linha diz **Não**: os testes do service
usam mock e nunca tocam no Redis, então nada quebrou quando o cache parou de funcionar.

## Por que a concorrência não se testa com mock

O bug do capítulo 7 está no **comportamento do PostgreSQL** (o `SELECT` que não trava, o lock
da linha, o `WHERE` reavaliado). Um `@Mock` do repository responde o que o teste mandou:

```
Mock:   thread A ─► mock.findById → 10     thread B ─► mock.findById → 10   (o mock decide)
Banco:  thread A ─► Postgres ┐ o banco decide quem espera
        thread B ─► Postgres ┘ e o que cada um enxerga
```

A divisão saudável: **mock** para a lógica do Java (os ramos de `reservarAtomico`), **banco
real** para a disputa. Hoje só a segunda existe.

## Armadilhas que apareceram, e o que ensinam

| Sintoma | Causa | Lição |
|---------|-------|-------|
| `ERROR: ERRO CRÍTICO ... Kafka não recebeu` no log dos testes | Um teste que **simula** a falha de propósito | `ERROR` em log de teste nem sempre é problema |
| `[LAB]` some do terminal | O Gradle esconde o `System.out` dos testes | Use `-i`; melhor, ponha os números na asserção (`.as(...)`) |
| `ERROR`/`WARN` do Kafka no fim da suíte | Corrida no desligamento do broker embutido | `@DirtiesContext` fecha na hora certa (um curativo) |
| Cache responde 200 e depois 500 | Só o *hit* passa pela desserialização | Teste de cache precisa de **duas** chamadas |

## Onde o teste ainda é frágil

- `EventoKafkaIntegrationTest` sobe a aplicação inteira e depende do Postgres e do Redis
  locais (`make infra-up`).
- `EstoqueConcorrenciaTest` grava no **banco de desenvolvimento**; se cair no meio, deixa
  lixo.
- O ideal é o teste **hermético**: traz a própria infraestrutura (**Testcontainers** com
  Postgres, Kafka e Redis), roda igual em qualquer máquina e no CI. É a etapa 7 do roteiro.

## Onde estamos

```mermaid
flowchart LR
    subgraph JA["Já existe e foi estudado"]
        A["Catálogo + cache"] --> B["Outbox → Kafka"] --> C["Consumer idempotente + DLT"] --> D["Estoque atômico<br/>(laboratório)"]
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
| Reserva de estoque correta (no teste) | Devolução de estoque por expiração |
| | Métricas, dashboard e teste de carga |

## Pontas soltas, juntas num lugar

- **Cache:** limpar após o commit (`transactionAware`), *stampede*, métricas (capítulo 2).
- **Outbox:** limpeza de bilhetes antigos; relay em várias réplicas (`SKIP LOCKED`); o
  `max.block.ms` que faz um ciclo durar 60 s na falha (capítulo 4).
- **Kafka:** `acks` e idempotência do producer não configurados; três dos quatro tópicos sem
  consumidor (capítulo 3).
- **Estoque:** `@CacheEvict` ao reservar; reserva ainda sem endpoint (capítulo 7).
- **Testes:** cache, outbox, DLT e `EstoqueServiceTest`; migrar para Testcontainers.

## Próximo passo

A etapa 2 do [roteiro](../roteiro-proximas-etapas.md): o **pedido** no `ticket-orders`, com
Outbox próprio, para depois ligar a saga que pede a reserva ao catálogo.

## Para fixar
<details><summary>1. Por que o teste do estoque não pode ser unitário com mock?</summary>
Porque o defeito vive no comportamento do banco sob concorrência, que o mock não tem. Só o
Postgres real reproduz a disputa.
</details>

<details><summary>2. O que seria um teste hermético?</summary>
Um que cria a própria infraestrutura (por exemplo, com Testcontainers) e não depende do
ambiente da máquina. Roda igual para qualquer pessoa e no CI.
</details>

<details><summary>3. Por que um teste de cache precisa de duas chamadas?</summary>
Porque a primeira só grava. É a segunda que lê de volta — e era exatamente ali que o cache
estava falhando sem ninguém notar.
</details>

---
Anterior: [7. Concorrência e estoque](07-concorrencia-e-estoque.md) · Índice:
[00-indice.md](00-indice.md)
