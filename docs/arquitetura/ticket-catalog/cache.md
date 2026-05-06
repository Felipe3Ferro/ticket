# Cache (Redis) — Arquitetura real no `ticket-catalog`

Estado do código em 2026-08-11. Padrão: **cache-aside** (`@Cacheable` / `@CacheEvict` via
proxy do Spring), backend Redis único (`docker-compose.yml`), sem cluster/replicação.

---

## 0. Glossário — o que é cada peça

| Termo | O que é |
|---|---|
| **Cache** | Dado guardado em memória (Redis) para não repetir a mesma pergunta ao Postgres. Uma estrutura chave → valor, sem query, só `GET`/`SET` por chave exata. |
| **Proxy** | Objeto gerado automaticamente pelo Spring que envolve o Service real. Intercepta a chamada ao método anotado **antes** dele rodar — é quem faz o `GET`/`SET` no Redis, não o seu código. |
| **`@Cacheable`** | Anotação de leitura: se a chave já está no Redis, devolve direto (o método real nunca roda); se não está, chama o método real e guarda o resultado. |
| **`@CacheEvict`** | Anotação de escrita: remove uma ou mais entradas do cache, porque o dado guardado ficou desatualizado. |
| **`@Caching`** | Agrupa vários `@CacheEvict`/`@Cacheable` no mesmo método, quando uma escrita precisa invalidar mais de um cache de uma vez. |
| **Key (chave)** | Identificador único de uma entrada no cache, montado via SpEL a partir dos parâmetros do método (ex: `#id`, `#eventoId + '_' + #id`). Não tem relação com o conteúdo guardado. |
| **TTL (time to live)** | Tempo até uma entrada expirar sozinha no Redis, mesmo sem nenhum `@CacheEvict` explícito. Configurado por cache em `CacheConfig.java`. |
| **Cache hit / miss** | Hit: a chave já estava no Redis (resposta rápida, sem tocar no Postgres). Miss: a chave não estava — vai ao banco e grava no Redis para a próxima vez. |
| **Cache-aside (lazy loading)** | O padrão usado aqui: a aplicação só escreve no cache quando um cache miss acontece; é responsabilidade explícita do código de escrita (`@CacheEvict`) limpar o que ficou obsoleto. |

---

## 1. Componentes e onde vivem no código

```mermaid
flowchart LR
    Ctrl["Controller"] --> Proxy["Spring Proxy\n(@Cacheable / @CacheEvict)"]
    Proxy -->|hit| Redis[(Redis)]
    Proxy -->|miss| Svc["Service real\n(EventoService / TipoIngressoService)"]
    Svc --> PG[(Postgres)]
    Svc -->|resultado| Proxy
    Proxy -->|SET, TTL| Redis

    classDef cfg fill:#00000000,stroke-dasharray: 3 3
    CC["CacheConfig.java\nRedisCacheManager, TTL por cache,\nGenericJacksonJsonRedisSerializer"]:::cfg -.configura.-> Proxy
    CK["CacheConstants.java\nCACHE_EVENTO / CACHE_EVENTOS /\nCACHE_TIPOS_INGRESSO"]:::cfg -.nomes.-> Proxy
```

O proxy intercepta a chamada **antes** do método real rodar — `GET`/`SET` no Redis
acontecem fora do corpo do método anotado.

---

## 2. Leitura com chave composta — `TipoIngressoService.buscarPorId`

```mermaid
sequenceDiagram
    participant Cliente
    participant Proxy as Spring Proxy (@Cacheable)
    participant Redis
    participant Metodo as buscarPorId() real
    participant Postgres

    Cliente->>Proxy: buscarPorId(eventoId, id)
    Proxy->>Proxy: avalia SpEL — key = eventoId + '_' + id
    Proxy->>Redis: GET tipos-ingresso::chave

    alt cache hit
        Redis-->>Proxy: valor encontrado
        Proxy-->>Cliente: retorna direto (método real NUNCA roda)
    else cache miss
        Redis-->>Proxy: nada encontrado
        Proxy->>Metodo: chama o método real
        Metodo->>Postgres: findByIdAndEventoId(id, eventoId)
        Postgres-->>Metodo: resultado
        Metodo-->>Proxy: TipoIngressoResponseDTO
        Proxy->>Redis: SET tipos-ingresso::chave (TTL configurado)
        Proxy-->>Cliente: retorna resultado
    end
```

## 3. Leitura com chave simples — `EventoService.buscarEventoPorId`

```mermaid
sequenceDiagram
    participant Cliente
    participant Proxy as Spring Proxy (@Cacheable)
    participant Redis
    participant Metodo as buscarEventoPorId() real
    participant Postgres

    Cliente->>Proxy: buscarEventoPorId(id)
    Proxy->>Proxy: key = #id (UUID.toString())
    Proxy->>Redis: GET evento::id

    alt cache hit
        Redis-->>Proxy: valor encontrado
        Proxy-->>Cliente: retorna direto
    else cache miss
        Redis-->>Proxy: nada encontrado
        Proxy->>Metodo: chama o método real
        Metodo->>Postgres: findByIdWithTiposIngresso(id)\n(fetch join — evita N+1)
        Postgres-->>Metodo: Evento + tiposIngresso
        Metodo-->>Proxy: EventoResponseDTO
        Proxy->>Redis: SET evento::id (TTL 10min)
        Proxy-->>Cliente: retorna resultado
    end
```

## 4. Escrita — invalidação em cascata (`TipoIngressoService.remover`)

```mermaid
flowchart TD
    A["remover(eventoId, id)"] --> B["Postgres: delete"]
    B --> C1["evict tipos-ingresso::eventoId_id"]
    B --> C2["evict tipos-ingresso::eventoId"]
    B --> C3["evict evento::eventoId"]
    B --> C4["evict eventos (allEntries)"]
```

Quatro caches diferentes guardam visões do mesmo dado (item individual, listagem do
evento, evento pai com sub-lista embutida, listagem geral) — esquecer um evict deixa uma
leitura "fantasma" servindo dado antigo até o TTL expirar.

---

## 5. Caches declarados (`CacheConfig.java` + `CacheConstants.java`)

| Cache | Constante | TTL | Chave (SpEL) |
|---|---|---|---|
| `eventos` | `CACHE_EVENTOS` | 5 min | fixa (`SimpleKey.EMPTY`, sem parâmetro) |
| `evento` | `CACHE_EVENTO` | 10 min | `#id` |
| `tipos-ingresso` | `CACHE_TIPOS_INGRESSO` | 5 min | `#eventoId` (listagem) ou `#eventoId + '_' + #id` (item) |
| qualquer outro | — | 10 min (default) | — |

`disableCachingNullValues()` ativo — busca vazia nunca fica presa em cache.

---

## 6. Serialização no Redis

```mermaid
flowchart LR
    Key["chave: evento::&lt;uuid&gt;"] -->|StringRedisSerializer| KeyBytes["bytes (texto puro)"]
    Value["valor: EventoResponseDTO"] -->|GenericJacksonJsonRedisSerializer\n+ activateDefaultTyping| ValueBytes["bytes JSON legível\n(com metadado de tipo @class)"]
```

`activateDefaultTyping(NON_FINAL)` grava o tipo Java junto no JSON — permite desserializar
de volta para o DTO correto sem configurar cada cache manualmente, restrito aos pacotes
`br.ferro.ticket` e `java.util` (`BasicPolymorphicTypeValidator`).

---

## 7. Mapa completo método → anotação → cache afetado

| Service | Método | Anotação | Cache(s) afetado(s) |
|---|---|---|---|
| `EventoService` | `criarEvento` | `@CacheEvict(allEntries)` | `eventos` |
| `EventoService` | `listarEventos` | `@Cacheable` | `eventos` |
| `EventoService` | `buscarEventoPorId` | `@Cacheable(key=#id)` | `evento::{id}` |
| `EventoService` | `removerEvento` | `@Caching` (2 evict) | `evento::{id}`, `eventos` |
| `TipoIngressoService` | `adicionar` | `@Caching` (3 evict) | `tipos-ingresso::{eventoId}`, `evento::{eventoId}`, `eventos` |
| `TipoIngressoService` | `listarPorEvento` | `@Cacheable(key=#eventoId)` | `tipos-ingresso::{eventoId}` |
| `TipoIngressoService` | `buscarPorId` | `@Cacheable(key=#eventoId+'_'+#id)` | `tipos-ingresso::{eventoId}_{id}` |
| `TipoIngressoService` | `remover` | `@Caching` (4 evict) | `tipos-ingresso::{eventoId}_{id}`, `tipos-ingresso::{eventoId}`, `evento::{eventoId}`, `eventos` |

---

## 8. Configurações que existem no Spring Data Redis mas não estão em uso

| Opção | Efeito | Por que ainda não está ligada |
|---|---|---|
| `.transactionAware()` | Só efetiva `@CacheEvict` após commit da `@Transactional` | Risco atual: evict antes do commit; rollback deixaria cache limpo mas Postgres com dado antigo |
| `.enableStatistics()` | Métricas de hit/miss no Micrometer | Sem observabilidade de cache hoje |
| `@Cacheable(sync = true)` | Só a 1ª thread vai ao banco em cache miss simultâneo | Nenhum método usa — risco de cache stampede em pico de tráfego |
