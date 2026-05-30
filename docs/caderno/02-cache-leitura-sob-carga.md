# Trezentos milissegundos é uma eternidade

*Capítulo 2 de 9 · 6 min de leitura · precisa do T1 e do T3, com pelo menos um evento criado*

O [capítulo 1](01-ponto-de-partida.md) apresentou o problema: mil pessoas fazendo a mesma
pergunta viram mil consultas idênticas ao banco, e o banco vira o gargalo. A solução foi o
**cache**. Este capítulo mostra como ele funciona por dentro, mede o ganho e explica como a
cópia é apagada quando o dado muda. Os problemas que ele traz estão no
[capítulo 3](03-problemas-do-cache.md).

- - -

## Como o cache funciona

Cache é uma cópia da resposta guardada num lugar mais rápido que a fonte original. Aqui o lugar
é o **Redis**, um programa que guarda pares *chave → valor* na memória RAM. A aplicação
decide, a cada leitura, entre dois caminhos:

```mermaid
flowchart LR
    R["Requisição"] --> P{"A chave está<br/>no Redis?"}
    P -->|"sim: HIT"| H["Responde da memória<br/>sem tocar no banco"]
    P -->|"não: MISS"| DB[("PostgreSQL")]
    DB --> S["Guarda no Redis<br/>com prazo (TTL)"] --> H2["Responde"]
```

| Termo | Significado |
|-------|-------------|
| **Hit** | A cópia existe: responde dela, sem ir ao banco |
| **Miss** | A cópia não existe: vai ao banco e guarda o resultado para as próximas |
| **Chave** | O "nome" da cópia no Redis, como `evento::61d18cab-...` |
| **TTL** | *Time to live*: depois desse prazo o Redis apaga a cópia sozinho |
| **Invalidação** | Apagar a cópia à mão quando o dado de origem muda |

Esse padrão — olhar o cache primeiro e só descer ao banco no miss — chama-se **cache-aside**.

## Medindo: sem cache e com cache

Para ver o Redis trabalhar, esvazie-o e deixe o comando `monitor` imprimindo cada comando que
ele recebe:

```bash
docker exec ticket-redis-catalog-1 redis-cli flushall
docker exec ticket-redis-catalog-1 redis-cli monitor
```

Em outro terminal, peça a lista de eventos três vezes, cronometrando:

```bash
for n in 1 2 3; do
  curl -s -o /dev/null -w "chamada $n: HTTP %{http_code} em %{time_total}s\n" \
    http://localhost:8081/api/v1/eventos
done
```

```
chamada 1: HTTP 200 em 0.304517s     ← miss: foi ao Postgres
chamada 2: HTTP 200 em 0.016006s     ← hit
chamada 3: HTTP 200 em 0.003017s     ← hit
```

| | Tempo | O que aconteceu |
|-|------:|-----------------|
| Sem cópia (miss) | 304 ms | Consulta ao Postgres, monta a resposta, guarda no Redis |
| Com cópia (hit) | 3 ms | Só lê do Redis |

De 304 ms para 3 ms é uma queda de cerca de cem vezes. Esse número não mede só o custo do
banco, porque a primeira chamada também paga custos de partida (abrir conexões, por exemplo).
Mesmo assim a direção é inequívoca, e o `monitor` conta o motivo:

```
"GET" "eventos::SimpleKey []"
"SET" "eventos::SimpleKey []" "[\"java.util.ImmutableCollections$ListN\",[{\"@class\":...}]]" "PX" "300000"
"GET" "eventos::SimpleKey []"
"GET" "eventos::SimpleKey []"
```

Na chamada 1 o `GET` não achou nada, o método rodou de verdade, e o resultado foi gravado com
`SET ... PX 300000`: o prazo (TTL) de 300 000 ms, cinco minutos. Nas chamadas 2 e 3 veio **só
o `GET`**: nenhum `SET`, nenhuma ida ao banco.

### Como ler o nome da chave

`eventos::SimpleKey []` parece um código sem sentido, mas é só o endereço da cópia no Redis.
**Não é um evento**: é a gaveta que guarda a **lista inteira** de eventos. O catálogo usa duas
gavetas, uma para cada tipo de pedido:

| Chave no Redis | O que tem dentro | Quem a preenche |
|----------------|------------------|-----------------|
| `eventos::SimpleKey []` | A **lista inteira** (todos os eventos de uma vez) | `GET /api/v1/eventos` |
| `evento::61d18cab-...` | **Um** evento só, o do id depois de `::` | `GET /api/v1/eventos/61d18cab-...` |

Repare em `eventos` (plural, a lista) contra `evento` (singular, um só). A chave sempre segue
o formato `<nome do cache>::<identificação>`. Por que a identificação da lista é o texto
estranho `SimpleKey []` é explicado logo abaixo, junto do código.

### Onde isso está no código

Tudo é uma anotação do Spring (o framework que organiza a aplicação Java), no
[`EventoService`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/service/EventoService.java):

```java
// EventoService.java — listarEventos
@Transactional(readOnly = true)
@Cacheable(value = CacheConstants.CACHE_EVENTOS)        // sem key: a chave vira SimpleKey []

// EventoService.java — buscarEventoPorId
@Cacheable(value = CacheConstants.CACHE_EVENTO, key = "#id")   // chave: evento::<id>
```

`@Cacheable` diz "antes de executar este método, procure no cache". Num hit, **o método nem
chega a executar**: quem responde é um *proxy* — um objeto que o Spring coloca na frente do
service para interceptar a chamada. O código do método é irrelevante no hit.

**De onde vem o `SimpleKey []`?** Cada resultado guardado precisa de uma chave. Quando a
anotação não define `key`, o Spring monta uma a partir dos **parâmetros do método**.
`listarEventos()` não recebe parâmetro nenhum, então a chave é "feita de zero parâmetros", que
o Spring escreve como `SimpleKey []` (os colchetes são a lista de parâmetros, vazia). Sem
parâmetro, só existe **uma** gaveta, a da lista inteira. Já `buscarEventoPorId` define
`key = "#id"`, e cada evento ganha a sua.

Os nomes dos caches são constantes em
[`CacheConstants`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConstants.java)
(`evento`, `eventos`, `tipos-ingresso`), nunca texto solto, para uma chave não ser escrita de
duas maneiras em dois lugares. Cada cache tem seu prazo, e dá para vê-los no Redis:

```bash
docker exec ticket-redis-catalog-1 redis-cli ttl 'eventos::SimpleKey []'
docker exec ticket-redis-catalog-1 redis-cli ttl 'evento::61d18cab-5722-4a24-8093-3189c3c1f0e8'
```

Cada linha tem três partes:

| Parte | O que faz |
|-------|-----------|
| `docker exec ticket-redis-catalog-1` | Roda um comando **dentro** do container do Redis, sem precisar instalar nada na sua máquina |
| `redis-cli ttl <chave>` | `redis-cli` é o cliente de linha de comando do Redis. `ttl` pergunta: "quantos segundos faltam para esta chave expirar?" |
| `'eventos::SimpleKey []'` | A chave consultada. Fica entre aspas simples por causa dos espaços e dos colchetes |

A primeira chave é a gaveta da **lista**; a segunda, a de **um evento** (troque o id pelo de um
evento seu). As duas foram explicadas na seção anterior.

```
291      # a lista: 5 minutos
589      # o evento individual: 10 minutos
```

O número é a contagem regressiva em segundos. A lista começa em 300 e o evento em 600, e
ambos descem até a chave sumir. Valores especiais: `-1` = existe e nunca expira; `-2` = a
chave **não existe** (ninguém a pediu ainda, foi invalidada ou já expirou).

**Por que 5 minutos para a lista e 10 para o evento?** Porque a lista muda mais: criar ou
remover *qualquer* evento a deixa errada, enquanto um evento individual só muda quando
*aquele* evento muda. É uma decisão de negócio, definida em
[`CacheConfig`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConfig.java):
dado que muda mais tem prazo mais curto, e se uma invalidação for esquecida, o dado errado da
lista dura menos.

## A conta: o dado pode ficar velho

Se o evento muda no banco, a cópia no Redis fica desatualizada. O projeto tem duas defesas, em
camadas.

**1. Invalidação.** Toda escrita apaga a cópia que ficou errada. Ao criar um evento novo, com
as duas chaves no Redis:

```bash
docker exec ticket-redis-catalog-1 redis-cli keys '*'
```

```
evento::61d18cab-5722-4a24-8093-3189c3c1f0e8
```

A chave `eventos::SimpleKey []` (a lista) sumiu, porque a lista passou a estar errada no instante
em que o evento nasceu. A `evento::61d18...` ficou, porque *aquele* evento não mudou. É escolha
explícita da anotação:

```java
// EventoService.java — criarEvento
@Transactional
@CacheEvict(value = CacheConstants.CACHE_EVENTOS, allEntries = true)  // só a lista
```

Quando o dado aparece em várias visões, a invalidação precisa alcançar todas. Remover um ingresso
afeta quatro, e o `remover` do
[`TipoIngressoService`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/service/TipoIngressoService.java)
lista as quatro à mão:

```mermaid
flowchart TD
    A["TipoIngressoService.remover"] --> B["delete no Postgres"]
    B --> C1["evict tipos-ingresso::eventoId_id"]
    B --> C2["evict tipos-ingresso::eventoId"]
    B --> C3["evict evento::eventoId"]
    B --> C4["evict eventos (todas)"]
```

**2. TTL.** Existe porque a invalidação é manual: alguém vai esquecer uma das quatro linhas.
Quando acontecer, o dado errado vive cinco ou dez minutos, não para sempre. O TTL não corrige a
invalidação; define o teto do prejuízo quando ela falha.

## O que levar

- O cache deixa a resposta mais rápida (304 ms para 3 ms), mas o dado pode estar velho.
- Quando o dado muda, é preciso apagar a cópia (invalidação).
- O TTL limita o estrago quando a invalidação falha.

Os problemas que o cache traz estão no [capítulo 3](03-problemas-do-cache.md).

---
Anterior: [Por que esta plataforma existe](01-ponto-de-partida.md) · Próximo:
[O evento removido que continuava no ar](03-problemas-do-cache.md)
