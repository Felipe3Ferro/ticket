# O evento removido que continuava no ar

*Capítulo 3 de 11 · 6 min de leitura · só precisa do Docker aberto*

O [capítulo 2](../02-cache-leitura-sob-carga/02-cache-leitura-sob-carga.md) mostrou como o cache funciona e quanto ele ganha.
Este mostra os problemas do cache mais simples, o que só **apaga** a cópia. Ele existe apenas nos
testes, para o erro poder ser visto. A solução, que a aplicação usa, está no
[capítulo 4](../04-solucoes-do-cache/04-solucoes-do-cache.md).

- - -

## O problema do acesso concorrente

Com uma requisição de cada vez, apagar a cópia quando o dado muda basta. Sob carga, leitura e
remoção acontecem **ao mesmo tempo**. Uma leitura que começou **antes** da remoção pode terminar
**depois** de o cache ter sido apagado:

```mermaid
sequenceDiagram
    participant A as Leitor A
    participant R as Redis
    participant DB as Postgres
    participant B as Remoção B
    A->>R: GET evento::X (miss)
    A->>DB: SELECT evento X
    DB-->>A: evento (ainda existe)
    B->>DB: DELETE evento X + COMMIT
    B->>R: DEL evento::X (invalida)
    A->>R: SET evento::X = evento antigo
    Note over R: o evento foi removido,<br/>mas o Redis o devolve por 10 min
```

Cada passo isolado está correto. O erro é a **ordem**: o leitor A leu o banco antes da
remoção, mas gravou no cache depois da invalidação, e com isso ressuscitou o dado. As leituras
seguintes mostram um evento que não existe mais, até o TTL expirar. A chance é pequena por
requisição, mas sob milhares delas por segundo deixa de ser rara.

### Reproduzindo o problema num teste

Uma corrida real depende de sorte. Por isso o teste **força a ordem**.
[`CacheComErroConcorrenciaTest`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/app/service/CacheComErroConcorrenciaTest.java)
usa Postgres e Redis reais. Para rodar só ele:

```bash
cd ticket-catalog && ./gradlew test --tests '*.CacheComErroConcorrenciaTest' -i | grep LAB
```

O truque é uma **trava** (`CountDownLatch`, um portão que só abre quando alguém manda) e um
*spy* (um objeto que vigia as chamadas de um bean real e permite interferir nelas). O spy
fica no mapper, que roda depois do `SELECT` e antes do `SET` no cache, e pausa o leitor ali:

```java
// CacheComErroConcorrenciaTest — o leitor A pausa depois de ler o banco
doAnswer(invocacao -> {
      Object leitura = invocacao.callRealMethod();     // roda o mapper de verdade
      if (pausarSoUmaVez.getAndSet(false)) {           // só a 1ª chamada: a do leitor
        leitorLeuOBanco.countDown();                   // avisa "já li o banco"
        liberarLeitor.await(ESPERA_SEGUNDOS, TimeUnit.SECONDS);   // espera o portão abrir
      }
      return leitura;
    })
    .when(eventoMapper).toResponseDTO(any());
```

Com o leitor parado, o teste executa os passos do diagrama na ordem:

| Passo | No teste | No diagrama |
|-------|----------|-------------|
| 1 | `buscarEventoPorId` numa outra thread; espera `leitorLeuOBanco` | A lê o banco e pausa |
| 2 | `removerEvento` na thread principal | B apaga e invalida |
| 3 | `liberarLeitor.countDown()` e espera o leitor terminar | A grava no cache |

**O método terminar não significa que o dado já está no Redis.** Medindo 12 execuções, a chave
só aparecia lá de 9 a 14 ms **depois** de `buscarEventoPorId` já ter devolvido a resposta. A
primeira versão do teste olhava o cache logo na linha seguinte: às vezes não achava nada e
falhava, sem haver erro nenhum. Por isso o teste agora **espera a chave aparecer**
(`aguardarNoCache`, até 2 s) e só então confere o cache. Por que existe esse atraso não foi
investigado.

Resultado, impresso pelo teste:

```
[LAB] existeNoBanco=false existeNoCache=true
```

O evento não existe no banco e o cache o devolve. Um segundo teste serve de **controle**: lê o
evento, depois remove, sem corrida, e o cache fica vazio. Isso mostra que a invalidação funciona
e que o defeito é só a ordem.

O teste da corrida **afirma o defeito** (`existeNoCache` é `true`): ele passa hoje porque o
problema existe.

## Mexer no cache antes do commit

**Commit** é o banco confirmando a mudança; **rollback** é o banco desfazendo. O cache não sabe
de nenhum dos dois: o que for apagado ou gravado nele vale na hora.

**O pior resultado é o cache guardar um dado que não existe no banco.** Todos passam a ver esse
dado até o TTL expirar. Isso acontece de dois jeitos quando um método `@Transactional` chama
outro que mexe no cache, porque o commit fica para o final do método de fora:

| | Apagar cedo demais | Gravar cedo demais |
|---|---|---|
| 1 | `removerEvento` apaga o cache, sem commit | Um evento novo é salvo, sem commit |
| 2 | Outra pessoa busca o evento, que ainda está no banco | `buscarEventoPorId` grava o evento no cache |
| 3 | O evento volta para o cache | Algo dá errado |
| 4 | **Commit**: sai do banco, fica no cache | **Rollback**: sai do banco, fica no cache |
| Resultado | Cache mostra um evento **removido** | Cache mostra um evento que **nunca existiu** |

O [`CacheComErroConcorrenciaTest`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/app/service/CacheComErroConcorrenciaTest.java)
reproduz os dois, usando o
[`EventoServiceComErro`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/app/service/EventoServiceComErro.java).
O `TransactionTemplate` (do Spring) faz o papel do método de fora:

```java
// apagar cedo demais
transactionTemplate.executeWithoutResult(status -> {
  eventoService.removerEvento(eventoId);                      // eventoService é o ComErro
  CompletableFuture.supplyAsync(                              // outra pessoa busca
      () -> eventoService.buscarEventoPorId(eventoId)).join();
});                                                           // commit

// gravar cedo demais
transactionTemplate.execute(status -> {
  Evento novo = eventoRepository.saveAndFlush(...);
  eventoService.buscarEventoPorId(novo.getId());              // grava no cache
  status.setRollbackOnly();                                   // rollback
  return novo.getId();
});
```

Nos dois, o teste termina com o evento **fora do banco e dentro do cache**.

## E se o Redis falhar na hora de apagar?

O banco remove o evento, mas o Redis está fora do ar e não apaga a cópia. Resultado:

- a API responde erro (`500`), mesmo com o evento já removido do banco;
- a cópia antiga pode continuar no Redis até o TTL expirar.

## Duas armadilhas que custaram caro

### O cache precisa saber o tipo do que guardou

O Redis não guarda objetos Java, só texto. Para transformar o texto de volta em objeto, o
Spring precisa saber qual era a classe. Por isso o valor gravado leva o nome dela:

```
{"@class":"br.ferro...EventoResponseDTO", ...}
```

Quando isso estava mal configurado no projeto, o primeiro `GET` funcionava (vinha do banco) e
**todos os seguintes davam `500`** (vinham do cache, que não conseguia ser lido).

### O cache não conserta consulta ruim

O cache faz ir **menos vezes** ao banco. Ele não deixa cada ida mais barata.

Um exemplo é o problema **N+1**: listar 50 eventos com uma consulta e depois fazer mais uma
para os ingressos de cada evento, 51 consultas no total.

## Outros problemas em aberto

| Problema | Por que importa |
|----------|-----------------|
| **Cache stampede** | Quando uma cópia muito pedida expira, milhares de requisições vão ao banco juntas |
| Sem métricas de hit e miss | Não dá para saber se o cache está ajudando |
| Estoque lido do cache | Estoque velho vende ingresso que não existe |
| Testes unitários sem Redis | O erro de tipo acima passou porque os testes do service não usam Redis |

## O que levar

- O pior problema é o cache guardar um dado que não existe no banco.
- Quando o dado muda, é preciso apagar a cópia, e a ordem importa.
- Com acessos ao mesmo tempo, uma leitura atrasada pode gravar a cópia velha de volta.
- O cache não resolve consulta ruim.

---
Anterior: [Trezentos milissegundos é uma eternidade](../02-cache-leitura-sob-carga/02-cache-leitura-sob-carga.md) · Próximo:
[O leitor atrasado grava onde ninguém lê](../04-solucoes-do-cache/04-solucoes-do-cache.md)
