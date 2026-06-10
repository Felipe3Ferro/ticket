# Trezentos milissegundos é uma eternidade

*Capítulo 2 de 11 · 6 min de leitura · precisa do T1 e do T3, com pelo menos um evento criado*

O [capítulo 1](../01-ponto-de-partida/01-ponto-de-partida.md) apresentou o problema: mil pessoas fazendo a mesma
pergunta viram mil consultas idênticas ao banco, e o banco vira o gargalo. A solução foi o
**cache**. Este capítulo mostra como ele funciona por dentro, mede o ganho e explica como a
cópia é apagada quando o dado muda. Os problemas que ele traz estão no
[capítulo 3](../03-problemas-do-cache/03-problemas-do-cache.md).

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
chamada 1: HTTP 200 em 0.066400s     ← miss: foi ao Postgres
chamada 2: HTTP 200 em 0.010984s     ← hit
chamada 3: HTTP 200 em 0.004658s     ← hit
```

| | Tempo | O que aconteceu |
|-|------:|-----------------|
| Sem cópia (miss) | 66 ms | Consulta ao Postgres, monta a resposta, guarda no Redis |
| Com cópia (hit) | 5 ms | Só lê do Redis |

Os tempos variam por máquina, mas a direção é inequívoca, e o `monitor` conta o motivo:

```
"GET" "versao::eventos"
"GET" "eventos::v57"
"SET" "eventos::v57" "[\"java.util.ImmutableCollections$ListN\",[{\"@class\":...}]]" "PX" "300000"
"GET" "versao::eventos"
"GET" "eventos::v57"
"GET" "versao::eventos"
"GET" "eventos::v57"
```

O primeiro `GET` de cada chamada pergunta a **versão** da lista, um número usado no nome da
chave. Na chamada 1 o `GET` de `eventos::v57` não achou nada, o método rodou de verdade, e o
resultado foi gravado com `SET ... PX 300000`: o prazo (TTL) de 300 000 ms, cinco minutos. Nas
chamadas 2 e 3 **não há `SET`**: nenhuma ida ao banco.

### Como ler o nome da chave

`eventos::v57` é o endereço da cópia no Redis. **Não é um evento**: é a gaveta que guarda a
**lista inteira** de eventos. O catálogo usa duas gavetas, uma para cada tipo de pedido:

| Chave no Redis | O que tem dentro | Quem a preenche |
|----------------|------------------|-----------------|
| `eventos::v57` | A **lista inteira** (todos os eventos de uma vez) | `GET /api/v1/eventos` |
| `evento::61d18cab-...:v0` | **Um** evento só, o do id depois de `::` | `GET /api/v1/eventos/61d18cab-...` |

Repare em `eventos` (plural, a lista) contra `evento` (singular, um só). A chave sempre segue
o formato `<nome do cache>::<identificação>`. O `v` no final é a versão: o
[capítulo 4](../04-solucoes-do-cache/04-solucoes-do-cache.md) explica por que ela existe.

### Onde isso está no código

Tudo é uma anotação do Spring (o framework que organiza a aplicação Java), no
[`EventoService`](../../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/service/EventoService.java):

```java
// EventoService.java — listarEventos
@Transactional(readOnly = true)
@Cacheable(value = CacheConstants.CACHE_EVENTOS, key = "@versaoCache.chaveDaListaDeEventos()")   // eventos::v<n>

// EventoService.java — buscarEventoPorId
@Cacheable(value = CacheConstants.CACHE_EVENTO, key = "@versaoCache.chaveDoEvento(#id)") // evento::<id>:v<n>
```

`@Cacheable` diz "antes de executar este método, procure no cache". Num hit, **o método nem
chega a executar**: quem responde é um *proxy* — um objeto que o Spring coloca na frente do
service para interceptar a chamada. O código do método é irrelevante no hit.

**O que é o `key`?** O nome da gaveta. Ele é uma expressão do Spring: `#id` é o parâmetro do
método, e `@versaoCache` é um objeto da aplicação, que aqui devolve o nome com a versão atual.

Os nomes dos caches são constantes em
[`CacheConstants`](../../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConstants.java)
(`evento` e `eventos`), nunca texto solto, para uma chave não ser escrita de duas maneiras em
dois lugares. Os ingressos (`/tipos-ingresso`) **não têm cache**: o que eles informam é preço e
estoque, que mudam a cada venda. Cada cache tem seu prazo, e dá para vê-los no Redis:

```bash
docker exec ticket-redis-catalog-1 redis-cli ttl 'eventos::v57'
docker exec ticket-redis-catalog-1 redis-cli ttl 'evento::61d18cab-5722-4a24-8093-3189c3c1f0e8:v0'
```

Cada linha tem três partes:

| Parte | O que faz |
|-------|-----------|
| `docker exec ticket-redis-catalog-1` | Roda um comando **dentro** do container do Redis, sem precisar instalar nada na sua máquina |
| `redis-cli ttl <chave>` | `redis-cli` é o cliente de linha de comando do Redis. `ttl` pergunta: "quantos segundos faltam para esta chave expirar?" |
| `'eventos::v57'` | A chave consultada. Troque pela que aparece no seu `monitor` |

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
[`CacheConfig`](../../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConfig.java):
dado que muda mais tem prazo mais curto, e se uma invalidação for esquecida, o dado errado da
lista dura menos.

## A conta: o dado pode ficar velho

Se o evento muda no banco, a cópia no Redis fica desatualizada. O projeto tem duas defesas, em
camadas.

**1. Invalidação.** Toda escrita precisa tirar de uso a cópia que ficou errada. A forma mais
simples é **apagá-la**, com uma anotação:

```java
// EventoServiceComErro.java (só nos testes) — removerEvento
@Caching(evict = {
    @CacheEvict(value = CACHE_EVENTO_COM_ERRO, key = "#id"),
    @CacheEvict(value = CACHE_EVENTOS_COM_ERRO, allEntries = true)
})
```

Apagar não basta com acessos simultâneos, como mostra o [capítulo 3](../03-problemas-do-cache/03-problemas-do-cache.md).
Por isso a aplicação **troca a versão**: a cópia antiga fica lá, mas ninguém mais a pede.

Quando o dado aparece em várias visões, a invalidação precisa alcançar todas. Remover um ingresso
afeta duas, e `versaoCache.invalidarEventoELista` troca as duas:

```mermaid
flowchart TD
    A["TipoIngressoService.remover"] --> B["delete no Postgres"]
    B --> C["commit"]
    C --> V1["INCR versao::evento::eventoId"]
    C --> V2["INCR versao::eventos"]
```

**2. TTL.** Existe porque a invalidação é manual: alguém vai esquecer uma dessas linhas.
Quando acontecer, o dado errado vive cinco ou dez minutos, não para sempre. O TTL não corrige a
invalidação; define o teto do prejuízo quando ela falha.

## O que levar

- O cache deixa a resposta mais rápida (66 ms para 5 ms), mas o dado pode estar velho.
- Quando o dado muda, a cópia precisa sair de uso (invalidação).
- O TTL limita o estrago quando a invalidação falha.

Os problemas que o cache traz estão no [capítulo 3](../03-problemas-do-cache/03-problemas-do-cache.md).

---
Anterior: [Por que esta plataforma existe](../01-ponto-de-partida/01-ponto-de-partida.md) · Próximo:
[O evento removido que continuava no ar](../03-problemas-do-cache/03-problemas-do-cache.md)
