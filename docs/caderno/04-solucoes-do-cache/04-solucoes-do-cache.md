# O leitor atrasado grava onde ninguém lê

*Capítulo 4 de 11 · 6 min de leitura · só precisa do Docker aberto*

O [capítulo 3](../03-problemas-do-cache/03-problemas-do-cache.md) mostrou três jeitos de o cache entregar um dado errado
ou derrubar a leitura. Este mostra a solução de cada um, que é a usada pela aplicação. O código
com defeito continua nos testes, para dar para rodar os dois e comparar.

| | Com o defeito (só nos testes) | Corrigido (a aplicação) |
|-|-------------------------------|-------------------------|
| Service | `EventoServiceComErro` | `EventoService` |
| Caches | `evento-com-erro`, `eventos-com-erro` | `evento`, `eventos` |
| Configuração | `CacheComErroConfig` | `CacheConfig` |
| Teste da ordem | `CacheComErroConcorrenciaTest` | `CacheConcorrenciaTest` |

- - -

## Chave com versão

Apagar a cópia não basta: o leitor atrasado a grava de novo. A saída é **mudar o nome** da
cópia. Cada evento ganha um contador no Redis (a **versão**), e a chave do cache leva o número
atual: `evento::<id>:v0`. Invalidar passa a ser somar 1. A lista tem o seu próprio contador
(`eventos::v0`), somado também quando um evento é criado.

```mermaid
sequenceDiagram
    participant A as Leitor A
    participant R as Redis
    participant DB as Postgres
    participant B as Remoção B
    participant C as Próximo leitor
    Note over R: contador de X = 0
    A->>R: GET contador de X
    R-->>A: 0, então minha chave é X:v0
    A->>DB: SELECT X
    DB-->>A: X (ainda existe)
    B->>DB: DELETE X + COMMIT
    B->>R: INCR contador de X
    Note over R: contador de X = 1<br/>quem chegar agora procura X:v1
    A->>R: SET X:v0 = dado velho (atrasado)
    C->>R: GET contador de X
    R-->>C: 1, então minha chave é X:v1
    C->>R: GET X:v1
    R-->>C: não existe
    C->>DB: SELECT X
    DB-->>C: não encontrado ✅
    Note over R: X:v0 ficou sem leitor<br/>e expira em 10 min
```

`X:v0` é a abreviação de `evento::X:v0`.

A ordem entre A e B é a mesma do capítulo 3. O que muda é que a gravação atrasada cai numa
chave que ninguém mais pede, e o TTL a apaga depois.

Quem calcula a chave é a classe
[`VersaoCache`](../../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/infra/config/VersaoCache.java),
chamada pela própria anotação no
[`EventoService`](../../../ticket-catalog/src/main/java/br/ferro/ticket/catalog/app/service/EventoService.java):

```java
@Cacheable(value = CacheConstants.CACHE_EVENTO, key = "@versaoCache.chaveDoEvento(#id)")
```

O detalhe que faz funcionar: o Spring calcula a chave **uma vez**, antes de o método rodar, e
usa a mesma na gravação. O leitor grava na versão que existia quando ele começou.

Não há `@CacheEvict`. Quem muda o dado chama o `VersaoCache`:

| Quando | Chamada | Troca |
|--------|---------|-------|
| Criar evento | `invalidarListaDeEventos()` | a lista |
| Remover evento | `invalidarEventoELista(id)` | o evento e a lista |
| Adicionar ou remover ingresso (`TipoIngressoService`) | `invalidarEventoELista(eventoId)` | o evento e a lista |

## Esperar o commit

São dois lados, com um mecanismo para cada:

| Lado | Mecanismo | No rollback |
|------|-----------|-------------|
| Invalidar | `VersaoCache` só soma 1 no `afterCommit` (o Spring avisa que o banco confirmou) | A versão não muda |
| Gravar | `.transactionAware()` no `CacheConfig` adia o `SET` | O `SET` é descartado |

Somar 1 **antes** do commit não resolveria: outra requisição ainda leria o dado antigo no banco
e o gravaria já na versão nova.

## Redis fora do ar

O banco é a fonte da verdade; o cache é um atalho. Sem o atalho, a versão corrigida continua:

| Momento | O que acontece |
|---------|----------------|
| Descobrir a versão | Usa uma chave inédita, o que força a ida ao banco |
| Erro no `GET` ou `SET` | O tratador de erro só registra no log, **apenas** para `evento` e `eventos` |
| Invalidação | A falha vai para o log; a escrita no banco continua valendo |

O `application.yml` limita a espera pelo Redis a **500 ms**. O padrão do cliente é 60 s: não
quebrar não basta se ninguém espera a resposta.

## Quem pode ser lido de volta do Redis

O valor guardado é JSON com o nome da classe em `@class`. Ao ler, o Jackson **cria a classe que
o JSON pede**. Se alguém alterar o valor no Redis, pode pedir uma classe com efeito colateral.
Um **validador de tipos** decide quais classes podem ser criadas. Ele faz uma de duas perguntas:

| Regra | Pergunta que faz |
|-------|------------------|
| `allowIfBaseType(p)` | O tipo **declarado** começa com `p`? |
| `allowIfSubType(p)` | A classe **real** que vai ser criada começa com `p`? |

A aplicação usa `allowIfSubType` com `br.ferro.ticket`, `java.util`, `java.math` e `java.time`
(`CacheConfig.redisSerializer()`): seus DTOs, a lista, o preço e as datas. A pergunta é feita
sobre o que vai ser criado, que é o que o JSON controla.

O `ValidadorDeTiposTest` roda sem Spring, Redis ou banco. O JSON adulterado é montado na mão
(`{"@class":"laboratorio.GadgetPerigoso"}`), e o construtor da classe acende um flag:

| Teste | Validador | Resultado |
|-------|-----------|-----------|
| `...AllowsAnything` | `allowIfSubType("")` (libera tudo) | A classe é criada, `EXECUTOU=true` |
| `...PackageIsNotAllowed` | O real da aplicação | Exceção antes de criar, `EXECUTOU=false` |
| `...PackageIsAllowed` | O real da aplicação | O DTO volta igual ao gravado |
| `...BaseType` | `allowIfBaseType("br.ferro.ticket")` | Recusa até o DTO legítimo |

O DTO gravado tem duas classes no JSON:

```json
{"@class":"br.ferro.ticket.catalog.app.dto.EventoResponseDTO", ...,
 "tiposIngresso":["java.util.ImmutableCollections$ListN",[]]}
```

No teste `...BaseType`, a leitura falha na **lista**: o tipo declarado do campo é
`java.util.List`, que não começa com `br.ferro.ticket`. Com `java.util` também liberado em
`allowIfBaseType`, o DTO foi lido e o `GadgetPerigoso` continuou recusado no nível de cima. A
regra por tipo declarado depende de como o Jackson define esse tipo em cada ponto do JSON; a
por classe real não.

## Vendo o erro e a solução

Na pasta `ticket-catalog`:

```bash
# o defeito acontecendo
./gradlew test --tests '*.CacheComErroConcorrenciaTest' -i | grep LAB

# a mesma ordem, corrigida
./gradlew test --tests '*.CacheConcorrenciaTest' -i | grep LAB
```

```
[LAB] existeNoBanco=false existeNoCache=true         ← com erro: evento removido no cache
[LAB] corrigido: chaveAntiga=true chaveAtual=false   ← corrigido
```

No corrigido, a cópia velha **foi gravada** (`chaveAntiga=true`), mas a próxima leitura não a
encontra.

O [`CacheRedisForaDoArTest`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/app/service/CacheRedisForaDoArTest.java)
aponta para uma porta sem Redis e mostra os dois comportamentos: a leitura com erro falha, e a
corrigida lê, lista e remove normalmente.

## O que continua em aberto

| Ponto | Consequência |
|-------|--------------|
| Cache stampede | Depois de uma troca de versão, várias requisições vão ao banco juntas |
| Estoque dentro da resposta em cache | Uma reserva precisará trocar a versão, ou o número fica velho |
| Uma leitura do Redis a mais por requisição | Custo para descobrir a versão |
| A invalidação falha entre o commit e o Redis | Cópia velha até o TTL; só o log avisa |
| Com o Redis fora, tudo vai ao banco | Sob carga, o banco recebe todas as leituras |

## O que levar

- Quando não dá para controlar a ordem, mude o nome da cópia.
- Cache só muda depois que o banco confirma.
- Cache fora do ar deve deixar a leitura mais lenta, não quebrada.
- O que vem do Redis é entrada não confiável: libere por classe real (`allowIfSubType`), em
  pacotes conhecidos.

---
Anterior: [O evento removido que continuava no ar](../03-problemas-do-cache/03-problemas-do-cache.md) · Próximo:
[O pedidos caiu e eu não consegui criar um evento](../05-problema-da-chamada-direta/05-problema-da-chamada-direta.md)
