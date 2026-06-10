# Roteiro: próximas etapas

Ordem sugerida para evoluir a TicketHigh, uma etapa por vez. Cada etapa tem objetivo, o que
construir e um critério de "pronto". A teoria de cada problema e o desenho da solução real
vão juntos num novo capítulo do [`caderno`](caderno/00-indice.md), no mesmo estilo dos
capítulos existentes (problema → ideia → código real → teste → "para fixar").

## Visão geral

```mermaid
flowchart LR
    E0[0. Base limpa] --> E1[1. Estoque atômico]
    E1 --> E2[2. Pedido no orders]
    E2 --> E3[3. Saga de reserva]
    E3 --> E4[4. Expiração]
    E3 --> E5[5. Métricas]
    E5 --> E6[6. Teste de carga]
    E4 --> E6
    E6 --> E7[7. Testcontainers]
    E7 --> E8[8. Hardening]
    E8 --> E9[9. Plataforma]
    E9 --> E10[10. Kubernetes local]
    E10 --> E11[11. Spring Cloud]
```

| # | Etapa | Serviço | Problema que resolve |
|---|-------|---------|----------------------|
| 0 | Base limpa | ambos | Alterações soltas no working tree |
| 1 | Estoque atômico | catalog | Overselling (vender mais do que existe) |
| 2 | Pedido | orders | Falta o núcleo do produto |
| 3 | Saga de reserva | ambos | Consistência entre dois bancos sem transação comum |
| 4 | Expiração | ambos | Estoque preso por pedido nunca pago |
| 5 | Métricas | ambos | Não dá para provar o que não se mede |
| 6 | Teste de carga | ambos | Provar a promessa de alta concorrência |
| 7 | Testcontainers | ambos | Testes que usam Postgres, Kafka e Redis reais |
| 8 | Hardening | ambos | Relay duplicado, outbox crescendo, compra dupla |
| 9 | Plataforma | raiz | CI, autenticação, gateway |
| 10 | Kubernetes local | raiz | Rodar em cluster, com réplicas e config fora da imagem |
| 11 | Spring Cloud | ambos | Decidir o que o Kubernetes já resolve e o que falta |

> **Onde mora o estoque:** `TipoIngresso.quantidadeDisponivel` é do **catálogo**. O orders
> não pode ler esse banco, então a reserva é pedida por evento (etapa 3).

---

## Etapa 0 — Base limpa

**Objetivo:** começar o trabalho novo sem pendências antigas misturadas.

- Revisar o `git status` (há alterações em controllers, `application.yml`, `Makefile`,
  `docker-compose.yml`, docs removidos e arquivos novos)
- Commitar em grupos coerentes, no padrão gitmoji do `CLAUDE.md`
- Conferir se os links de `docs/00-LEIA-PRIMEIRO.md` ainda apontam para arquivos existentes

**Pronto quando:** `git status` está limpo e `make infra-up` + os dois serviços sobem.

---

## Etapa 1 — Estoque atômico (catalog)

**Objetivo:** reservar ingressos sem nunca passar de `quantidade_disponivel`.

```mermaid
sequenceDiagram
    participant A as Requisição A
    participant B as Requisição B
    participant DB as ticketdb
    Note over A,DB: Ingênuo: ler, subtrair, salvar
    A->>DB: SELECT qtd (=1)
    B->>DB: SELECT qtd (=1)
    A->>DB: UPDATE qtd = 0
    B->>DB: UPDATE qtd = 0
    Note over A,B: Dois compraram 1 ingresso
    Note over A,DB: Correto: condição dentro do UPDATE
    A->>DB: UPDATE ... WHERE qtd >= 1
    B->>DB: UPDATE ... WHERE qtd >= 1
    DB-->>B: 0 linhas afetadas, recusa
```

**Fazemos:**
1. Checar [`caderno/10-concorrencia-e-estoque`](caderno/10-concorrencia-e-estoque/10-concorrencia-e-estoque.md) — já cobre este problema; se faltar algo, estender esse capítulo em vez de criar um novo doc
2. Teste que dispara N threads contra a versão ingênua e **comprova a falha**
3. Método no `TipoIngressoRepository`:
   `UPDATE ... SET quantidade_disponivel = quantidade_disponivel - :n WHERE id = :id AND quantidade_disponivel >= :n`
   (retorno `0` = sem estoque)
4. `TipoIngressoService.reservar(id, quantidade)` com `@CacheEvict` do tipo e do evento
5. Repetir o teste de threads: estoque nunca fica negativo

**Alternativas a comparar no doc:** lock otimista (`@Version`), lock pessimista
(`FOR UPDATE`) e `DECR` no Redis. Escolhemos o `UPDATE` condicional pela simplicidade e
por não depender de segunda fonte de verdade.

**Pronto quando:** teste concorrente passa e o doc explica por que a versão ingênua falha.

---

## Etapa 2 — Pedido (orders)

**Objetivo:** o orders criar pedidos e publicar eventos.

**Fazemos:**
1. Migration `V2__criar_pedidos.sql` (`pedidos`, `itens_pedido`) e `V3__outbox_eventos.sql`
2. Entidade `Pedido` com status `PENDENTE`, `CONFIRMADO`, `CANCELADO`, `EXPIRADO`
3. `POST /api/v1/pedidos` e `GET /api/v1/pedidos/{id}` com DTOs, MapStruct e
   `GlobalExceptionHandler`
4. **Outbox no orders**, duplicando o padrão do catálogo (`OutboxPublisher`, `OutboxRelay`;
   serviços não compartilham código)
5. Evento `tickethigh.orders.pedido.criado` em `KafkaTopics`
6. Testes: controller (201, 400, 404) e service (`verify` de `save` e `registrar`)

```mermaid
flowchart LR
    C[Cliente] -->|POST /pedidos| P[PedidoController]
    P --> S[PedidoService]
    S -->|mesma transação| DB[(ordersdb)]
    S --> O[OutboxPublisher]
    O --> DB
    R[OutboxRelay] --> DB
    R --> K{{Kafka}}
```

**Pronto quando:** o pedido nasce `PENDENTE` e o evento `pedido.criado` aparece no tópico.

---

## Etapa 3 — Saga de reserva (os dois serviços)

**Objetivo:** confirmar ou recusar o pedido conforme o estoque, sem transação distribuída.
*Saga* é uma sequência de transações locais ligadas por eventos.

```mermaid
sequenceDiagram
    participant O as orders
    participant K as Kafka
    participant C as catalog
    O->>K: pedido.criado (via outbox)
    K->>C: consome (idempotente)
    C->>C: reservar() atômico
    alt há estoque
        C->>K: estoque.reservado (via outbox)
    else sem estoque
        C->>K: estoque.recusado (via outbox)
    end
    K->>O: consome (idempotente)
    O->>O: CONFIRMADO ou CANCELADO
```

**Fazemos:**
1. Catálogo passa a ser **consumidor**: tabela `mensagens_processadas`, consumer,
   `KafkaErrorHandlerConfig` (retentativas + DLT), como no orders
2. Catálogo reutiliza `reservar()` da etapa 1 e publica o resultado pela outbox
3. Orders consome `estoque.reservado` / `estoque.recusado` e atualiza o status
4. Constantes de tópico duplicadas nos dois lados
5. Doc `arquitetura/saga-reserva.md` (visual primeiro) e atualização dos `CLAUDE.md`
   (catálogo deixa de ser "consome nada")

**Atenção:** reserva + registro do ID + gravação na outbox ficam na **mesma transação**.

**Pronto quando:** pedido com estoque vira `CONFIRMADO`, sem estoque vira `CANCELADO`, e
reenviar a mesma mensagem não reserva duas vezes.

---

## Etapa 4 — Expiração de reserva

**Objetivo:** devolver o estoque de pedidos que não foram concluídos.

- Job `@Scheduled` no orders: pedidos `PENDENTE` além do prazo viram `EXPIRADO` e publicam
  `pedido.expirado`
- Catálogo consome e **devolve** a quantidade (compensação da saga), de forma idempotente
- Prazo configurável em `application.yml`

**Pronto quando:** estoque volta ao valor original após o prazo.

---

## Etapa 5 — Métricas e dashboard

**Objetivo:** enxergar o sistema sob carga.

| Métrica (`MeterRegistry`) | Serviço | Mostra |
|---------------------------|---------|--------|
| `pedidos.criados` / `pedidos.confirmados` / `pedidos.cancelados` | orders | Funil de compra |
| `outbox.pendentes` (gauge) | ambos | Relay atrasado |
| `estoque.recusas` | catalog | Esgotamento |
| lag do consumer | ambos | Consumidor atrás do produtor |
| mensagens na DLT | ambos | Falhas definitivas |

- Dashboard no Grafana e alerta para DLT com mensagem
- Opcional: tracing distribuído (Micrometer Tracing + OpenTelemetry)

**Pronto quando:** o dashboard mostra o fluxo de um pedido de ponta a ponta.

---

## Etapa 6 — Teste de carga

**Objetivo:** provar a alta concorrência com números.

- Script k6: muitos usuários disputando poucos ingressos
- Cenário A (versão ingênua da etapa 1): mostra overselling
- Cenário B (versão atômica): estoque nunca negativo, pedidos confirmados = estoque inicial
- Registrar vazão (req/s), latência p95 e gargalos encontrados em doc próprio

**Pronto quando:** existe um relatório comparando A e B.

---

## Etapa 7 — Testcontainers

**Objetivo:** testes de integração com infraestrutura real.

- Postgres e Redis via Testcontainers: **feito**
- Falta o Kafka via Testcontainers (hoje é o embutido)
- Teste ponta a ponta da saga (etapa 3) e do retry/DLT
- Poucos testes `@SpringBootTest`, conforme a pirâmide do `CLAUDE.md`

---

## Etapa 8 — Hardening

| Item | Problema | Solução |
|------|----------|---------|
| Relay em várias instâncias | Publica o mesmo bilhete duas vezes | `FOR UPDATE SKIP LOCKED` ou ShedLock |
| Outbox crescendo | Linhas enviadas nunca saem | Job de limpeza de `enviado_em` antigo |
| Compra duplicada | Duplo clique cria dois pedidos | Header `Idempotency-Key` no `POST /pedidos` |
| Bots | Abuso do endpoint de compra | Rate limit (Bucket4j + Redis) |

---

## Etapa 9 — Plataforma

- CI no GitHub Actions: build e testes dos dois serviços
- Dockerfile por serviço e subida completa pelo compose
- Autenticação (Keycloak + JWT) e API Gateway
- Schema Registry para evoluir o contrato do Kafka

---

## Etapas 10 e 11 — Kubernetes local e Spring Cloud

Subir a plataforma em um cluster `kind` na própria máquina (custo zero) e decidir quais
peças do Spring Cloud ainda valem depois disso. Detalhes, manifests e glossário em
[`roteiro-plataforma-kubernetes.md`](roteiro-plataforma-kubernetes.md).

Vêm **depois** da etapa 9 de propósito: containerizar algo que ainda não tem endpoint de
compra, métrica nem teste de carga só adiantaria o YAML, não o aprendizado. A etapa 10
também é o momento natural de resolver o relay duplicado da etapa 8, porque rodar com 2
réplicas transforma esse risco em bug visível.

---

## Como trabalhamos cada etapa

1. Ler o código afetado e alinhar o desenho (diagrama) antes de codar
2. Implementar com testes (AAA, `@DisplayName`, Spring Boot 4)
3. Escrever ou estender o capítulo correspondente em `docs/caderno/` (problema + solução
   real) quando houver um conceito novo
4. Atualizar o `CLAUDE.md` do serviço e `docs/00-LEIA-PRIMEIRO.md`
5. Commit no padrão gitmoji, um por assunto

Relacionados: [`00-LEIA-PRIMEIRO.md`](00-LEIA-PRIMEIRO.md) ·
[`caderno/07-dual-write-e-outbox`](caderno/07-dual-write-e-outbox/07-dual-write-e-outbox.md) ·
[`caderno/08-idempotencia`](caderno/08-idempotencia/08-idempotencia.md)
