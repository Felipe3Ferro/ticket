# 2. Cache: leitura sob carga

Primeiro problema de desempenho: milhares de pessoas pedindo a mesma lista de eventos. Você
vai ver a mesma requisição cair de **300 ms para 3 ms** e, logo depois, vai ver o preço
disso.

Bancada: [`00-indice.md`](00-indice.md) (T1 e T3). Tenha pelo menos um evento criado.

## O que eu quero entender
- Por que o banco vira gargalo se a resposta é sempre a mesma?
- Como eu **vejo** que a resposta veio da memória e não do banco?
- Que novo problema o cache cria?

## O problema

O catálogo é **muito mais lido do que escrito**. Num dia de venda, todo mundo pergunta
"quais eventos existem?" ao mesmo tempo, e cada pergunta vira uma consulta ao PostgreSQL com
resposta idêntica. O recurso mais caro da arquitetura trabalha à toa.

## Faça acontecer: a mesma pergunta, três vezes

No **T3**, limpe o Redis e deixe-o **sob observação** (este comando fica rodando e imprime
cada comando que o Redis recebe):

```bash
docker exec ticket-redis-catalog-1 redis-cli flushall
docker exec ticket-redis-catalog-1 redis-cli monitor
```

Abra **outro terminal** (T4) e peça a lista de eventos três vezes, medindo o tempo:

```bash
for n in 1 2 3; do
  curl -s -o /dev/null -w "chamada $n: HTTP %{http_code} em %{time_total}s\n" \
    http://localhost:8081/api/v1/eventos
done
```

```
chamada 1: HTTP 200 em 0.304517s
chamada 2: HTTP 200 em 0.016006s
chamada 3: HTTP 200 em 0.003017s
```

E, no T3, o Redis mostra exatamente **por que**:

```
"GET" "eventos::SimpleKey []"
"SET" "eventos::SimpleKey []" "[\"java.util.ImmutableCollections$ListN\",[{\"@class\":...}]]" "PX" "300000"
"GET" "eventos::SimpleKey []"
"GET" "eventos::SimpleKey []"
```

> **→ O que acabou de acontecer:**
> - **Chamada 1 (miss):** `GET` não achou nada → o método rodou de verdade, foi ao Postgres,
>   e o resultado foi gravado com `SET ... PX 300000` (300 000 ms = 5 minutos de TTL).
> - **Chamadas 2 e 3 (hit):** só `GET`. **Nenhum `SET`, nenhuma ida ao banco** — e o tempo
>   caiu de 304 ms para 3 ms, cem vezes menos.
>
> Repare que na chamada 2 o método `listarEventos` **não executou**. Quem respondeu foi o
> proxy do Spring, antes do método.

Pare o `monitor` com `Ctrl+C`.

Esse padrão se chama **cache-aside**: consulta o cache primeiro e só no *miss* vai ao banco
e guarda o resultado.

```mermaid
flowchart LR
    R["Requisição"] --> P{"Está no Redis?"}
    P -->|"sim (hit)"| H["Responde da memória<br/>sem tocar no banco"]
    P -->|"não (miss)"| DB[("PostgreSQL")]
    DB --> S["Guarda no Redis<br/>com TTL"] --> H2["Responde"]
```

## O código

Uma anotação faz tudo isso:

```java
// ticket-catalog/.../app/service/EventoService.java:42
@Transactional(readOnly = true)
@Cacheable(value = CacheConstants.CACHE_EVENTOS)        // [caderno] sem key: SimpleKey [] (sem parâmetros)
public List<EventoResponseDTO> listarEventos() { ... }

// EventoService.java:51
@Cacheable(value = CacheConstants.CACHE_EVENTO, key = "#id")   // [caderno] chave = evento::<id>
public EventoResponseDTO buscarEventoPorId(UUID id) { ... }
```

Os nomes de cache são constantes em
[`CacheConstants.java`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConstants.java)
(`evento`, `eventos`, `tipos-ingresso`) — nunca texto solto.

## Faça acontecer: cada cache tem seu próprio prazo

```bash
docker exec ticket-redis-catalog-1 redis-cli keys '*'
docker exec ticket-redis-catalog-1 redis-cli ttl 'eventos::SimpleKey []'
docker exec ticket-redis-catalog-1 redis-cli ttl 'evento::61d18cab-5722-4a24-8093-3189c3c1f0e8'
```

```
eventos::SimpleKey []
evento::61d18cab-5722-4a24-8093-3189c3c1f0e8
291      # → a lista: 5 minutos
589      # → o evento: 10 minutos
```

Esses dois prazos são uma **decisão de negócio** escrita no
[`CacheConfig.java:62`](../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/CacheConfig.java):
dado que muda mais tem TTL mais curto. O comentário do arquivo diz isso, e o `ttl` do Redis
prova que vigora.

## O preço: o dado pode ficar velho

Se o evento muda no banco, a cópia no Redis fica **desatualizada**. Duas defesas:

| Defesa | O que faz |
|--------|-----------|
| **Invalidação** (`@CacheEvict`) | Toda escrita apaga a cópia que ficou velha |
| **TTL** (*time to live*) | A cópia expira sozinha; se alguém esquecer de invalidar, o erro dura minutos, não para sempre |

### Faça acontecer: a escrita apagando a cópia

Com as duas chaves no Redis, crie um evento novo e olhe as chaves de novo:

```bash
curl -s -o /dev/null -X POST http://localhost:8081/api/v1/eventos \
  -H 'Content-Type: application/json' \
  -d '{"nome":"Invalidacao","dataHora":"2030-12-31T20:00:00","local":"Teste",
       "tiposIngresso":[{"nomeSetor":"Pista","preco":10.00,"quantidadeDisponivel":5}]}'
docker exec ticket-redis-catalog-1 redis-cli keys '*'
```

```
evento::61d18cab-5722-4a24-8093-3189c3c1f0e8
```

> **→ O que acabou de acontecer:** a chave `eventos::SimpleKey []` **sumiu** — a lista estava
> errada no instante em que o evento novo nasceu, então foi apagada. Já
> `evento::61d18...` **ficou**, e com razão: *aquele* evento não mudou. Quem decide isso é a
> anotação:

```java
// EventoService.java:29
@Transactional
@CacheEvict(value = CacheConstants.CACHE_EVENTOS, allEntries = true)  // [caderno] só a lista
public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) { ... }
```

### Invalidação em cascata

Um mesmo dado aparece em várias "visões". Remover um ingresso precisa limpar as quatro, e
`TipoIngressoService.remover` lista as quatro à mão:

```mermaid
flowchart TD
    A["TipoIngressoService.remover"] --> B["delete no Postgres"]
    B --> C1["evict tipos-ingresso::eventoId_id"]
    B --> C2["evict tipos-ingresso::eventoId"]
    B --> C3["evict evento::eventoId"]
    B --> C4["evict eventos (todas)"]
```

Esquecer uma delas serve dado antigo até o TTL vencer — e é o TTL que limita o estrago.

## A armadilha da serialização

O valor que você viu no `SET` carrega metadado de tipo:

```
["java.util.ImmutableCollections$ListN",[{"@class":"br.ferro.ticket.catalog.app.dto.EventoResponseDTO",...}]]
```

Isso não é enfeite. O cache guarda **bytes** e devolve `Object`; sem saber o tipo concreto,
o Spring não consegue reconstruir o DTO na volta. Duas regras saem daí, e as duas estão
comentadas no `CacheConfig`:

| Regra | Por quê |
|-------|---------|
| O tipo precisa ser gravado **na raiz**, não só nas propriedades | Os DTOs são `record` (classes finais) e um método pode devolver `List`; sem tipo na raiz, a leitura falha com `SerializationException` |
| O validador usa `allowIfSubType`, não `allowIfBaseType` | O valor é lido como `Object`, então o tipo **base** é sempre `Object`; quem precisa ser autorizado é o tipo **concreto** lido do JSON |

Sintoma de errar isso: o primeiro `GET` responde 200 e **todo `GET` seguinte responde 500** —
porque só o hit passa pela leitura. Um cache que nunca serve hit falha exatamente onde
ninguém olha.

## Um problema parente: N+1

O cache não resolve tudo. No *miss*, o método roda e consulta o Postgres. Se essa consulta
for ruim, o cache só esconde o problema até a cópia expirar.

**Faça acontecer:** suba o catálogo mostrando o SQL (sem editar arquivo nenhum) e repita o
`GET` com o Redis vazio.

```bash
# no T1, em vez de make catalog-dev
cd ticket-catalog && SPRING_JPA_SHOW_SQL=true ./gradlew bootRun
```

```sql
-- no T1, ao chamar GET /api/v1/eventos
select distinct e1_0.id, e1_0.data_hora, e1_0.descricao, e1_0.local, e1_0.nome,
       ti1_0.evento_id, ti1_0.id, ti1_0.nome_setor, ti1_0.preco, ti1_0.quantidade_disponivel
from evento e1_0
left join tipo_ingresso ti1_0 on e1_0.id=ti1_0.evento_id
```

> **→ O que acabou de acontecer:** **uma** consulta trouxe os eventos **e** os ingressos de
> todos eles, por causa do `left join`. Sem isso, o Hibernate buscaria os ingressos de cada
> evento separadamente: 50 eventos = 1 + 50 = **51 idas ao banco**. Esse é o **N+1**, e o
> remédio é o *fetch join*:

```java
// ticket-catalog/.../domain/repository/EventoRepository.java:13
@Query("SELECT DISTINCT e FROM Evento e LEFT JOIN FETCH e.tiposIngresso")
List<Evento> findAllWithTiposIngresso();
```

Os dois andam juntos: o cache diminui **quantas vezes** você vai ao banco; o *fetch join*
diminui **quanto custa** cada ida.

## O que ficou em aberto

| Risco | O que acontece | Saída pronta no Spring, ainda não ligada |
|-------|----------------|-------------------------------------------|
| Evict antes do commit | Um rollback deixa o cache limpo e o banco com o dado antigo | `.transactionAware()` no `RedisCacheManager` |
| **Cache stampede** | Quando uma cópia popular expira, milhares de requisições vão ao banco juntas pela mesma chave | `@Cacheable(sync = true)` |
| Sem métricas | Não medimos quantas respostas saem da memória | `.enableStatistics()` |

As duas primeiras estão comentadas no fim do `CacheConfig`, justamente como pendência.

**A quantidade de ingressos não deve ser lida de um cache comum**: ela muda a cada compra.
Isso volta no capítulo 7.

## Como provamos
**Lacuna: não existe teste automatizado do cache.** Nada afirma que o segundo `GET` sai do
Redis, nem que o `@CacheEvict` limpa as quatro visões — e foi por isso que a falha de
serialização descrita acima passou despercebida: os testes do service usam mock e nunca
tocam no Redis. O `EventoServiceTest` tem um teste chamado "sem queries N+1", mas é unitário
e não conta consultas de verdade.

Enquanto não existir, a prova é o laboratório deste capítulo. O caminho profissional é um
teste de integração com um Redis descartável (Testcontainers, capítulo 8).

## O que eu aprendi
1. Cache troca **frescor** por **velocidade**: 304 ms → 3 ms, com dado que pode envelhecer.
2. No *hit* o método anotado **nem roda**; quem responde é o proxy do Spring.
3. Invalidação é escolha caso a caso: criar evento mata a lista, não o evento individual.
4. N+1 é lentidão sem cache nenhum: o remédio é a consulta, não a memória.

## Para fixar
<details><summary>1. Como você prova, sem olhar o código, que a 2ª chamada não foi ao banco?</summary>
Pelo <code>redis-cli monitor</code>: no miss aparecem <code>GET</code> e <code>SET</code>; no
hit, só <code>GET</code>. Com <code>SPRING_JPA_SHOW_SQL=true</code>, dá para ver também que
nenhum SQL é disparado no hit.
</details>

<details><summary>2. Por que toda cópia precisa de TTL, mesmo existindo <code>@CacheEvict</code>?</summary>
Porque alguém pode esquecer de invalidar uma visão. O TTL limita o estrago ao tempo de
expiração (5 ou 10 minutos, aqui).
</details>

<details><summary>3. Por que o JSON no Redis guarda <code>@class</code>?</summary>
Porque o valor é lido de volta como <code>Object</code>. Sem o tipo concreto gravado, o
Spring não reconstrói o DTO e o hit estoura com <code>SerializationException</code>.
</details>

---
Anterior: [1. Ponto de partida](01-ponto-de-partida.md) · Próximo:
[3. Mensageria e Kafka](03-mensageria-e-kafka.md)
