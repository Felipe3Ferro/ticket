# 7. Concorrência e estoque

O problema que dá nome à plataforma: muita gente comprando o mesmo ingresso ao mesmo tempo.
Aqui você vai **vender 50 ingressos de um estoque de 10** e depois consertar isso de duas
maneiras.

Bancada: só a infra (`make infra-up`) — este capítulo roda por **teste**, não pela API.

## O que eu quero entender
- Como se vende mais ingressos do que existem (*overselling*)?
- Por que `synchronized` e semáforo não resolvem?
- O que o banco garante sozinho e o que ele não garante?

## Faça acontecer: a venda que não fecha

O `EstoqueConcorrenciaTest` dispara **50 compradores ao mesmo tempo** (um `CountDownLatch`
funciona como tiro de largada) disputando **10 ingressos**. Rode só a versão ingênua:

```bash
cd ticket-catalog
./gradlew cleanTest test --tests '*EstoqueConcorrenciaTest.reservarIngenuo*' -i | grep "\[LAB\]"
```

O `-i` é necessário: sem ele o Gradle esconde o `System.out` dos testes.

```
[LAB] vendidos=50 recusados=0 estoqueFinal=3 (inicial=10)
```

Rode de novo. E de novo.

```
[LAB] vendidos=50 recusados=0 estoqueFinal=8 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=5 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=5 (inicial=10)
```

> **→ O que acabou de acontecer:** três absurdos em uma linha.
> - **vendidos=50** de um estoque de 10: ninguém foi recusado.
> - **estoqueFinal=3** — ainda sobrou estoque *depois* de vender cinco vezes o que existia.
>   As contas não fecham: 50 vendidos + 3 restantes ≠ 10.
> - O número muda a cada execução (3, 8, 5, 5). Esse é o retrato de uma **race condition**:
>   o resultado depende de quem chegou primeiro, e ninguém controla isso.
>
> Um bug que dá resultado diferente a cada rodada é o pior tipo: ele passa no teste manual.

## O problema: ler, conferir, gravar

É a primeira ideia de qualquer um, escrita de propósito no código:

```java
// ticket-catalog/.../app/service/EstoqueService.java:18
// ⚠️ Ingênuo de propósito (etapa 1 do roteiro): lê, confere em Java, subtrai e grava.
@Transactional
public void reservarIngenuo(UUID tipoIngressoId, int quantidade) {
  TipoIngresso tipo = tipoIngressoRepository.findById(tipoIngressoId).orElseThrow(...);  // 1. lê
  if (tipo.getQuantidadeDisponivel() < quantidade)                                       // 2. confere
      throw new EstoqueInsuficienteException(...);
  tipo.setQuantidadeDisponivel(tipo.getQuantidadeDisponivel() - quantidade);             // 3. subtrai
  tipoIngressoRepository.save(tipo);                                                     // 4. grava
}
```

Com um comprador por vez, funciona. Com dois ao mesmo tempo, o passo 2 usa um valor que **já
está velho**:

```mermaid
sequenceDiagram
    participant A as Comprador A
    participant B as Comprador B
    participant DB as Postgres (estoque = 1)
    A->>DB: SELECT → 1
    B->>DB: SELECT → 1  (não esperou: o SELECT não trava)
    Note over A,B: os dois conferem "1 ≥ 1" e passam
    A->>DB: UPDATE estoque = 0
    B->>DB: UPDATE estoque = 0  (sobrescreve com o MESMO 0)
    Note over A,DB: 2 vendidos, estoque real 1, banco diz 0
```

O erro se chama **race condition** (condição de corrida) do tipo *check-then-act* (verificar
e depois agir), e o efeito no dado é o **lost update** (atualização perdida). A pergunta que
denuncia o risco em qualquer sistema: **"entre eu ler e eu gravar, alguém pode ter mudado o
dado?"**

### O banco não protege isso sozinho
- Cada comando é atômico, e dois `UPDATE` na mesma linha esperam um ao outro.
- Mas o `SELECT` comum **não trava nada**: o PostgreSQL usa **MVCC** (cada transação enxerga
  uma cópia consistente, e quem lê não bloqueia quem escreve). Ótimo para desempenho, e é
  exatamente a brecha.
- O banco não tem como saber que o `UPDATE qtd = 0` do B nasceu de uma leitura velha. Para
  ele, o comando é válido. A regra "não vender sem estoque" está no Java, e ele só vê
  comandos soltos.

## Por que `synchronized` e semáforo não resolvem

| Termo | O que é | Memória |
|-------|---------|---------|
| **Thread** | Linha de execução dentro de uma JVM | Compartilhada com as outras threads **da mesma JVM** |
| **Processo (JVM)** | Um programa Java rodando | Própria, isolada |
| **Instância / réplica** | Um processo rodando o mesmo projeto (8081 e 8083 são duas) | Cada uma tem a sua |

`synchronized`, `Semaphore` e o canal do Go coordenam **threads de um processo**. Com duas
réplicas atrás de um balanceador (o normal em alta carga), cada uma tem o seu próprio
semáforo e as duas vendem o último ingresso. A trava precisa ficar onde **todas as réplicas
enxergam**: o banco.

> O teste deste capítulo usa 50 threads de **uma** JVM, então ali um `synchronized`
> funcionaria — e é justamente por isso que ele enganaria. O cenário de produção é outro.

## Faça acontecer: as duas versões corretas

```bash
./gradlew cleanTest test --tests '*EstoqueConcorrenciaTest' -i | grep "\[LAB\]"
```

```
[LAB] com lock: vendidos=10 recusados=40 estoqueFinal=0 (inicial=10)
[LAB] atomico: vendidos=10 recusados=40 estoqueFinal=0 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=3 (inicial=10)
```

> **→ O que acabou de acontecer:** nas duas versões corretas, **10 vendidos + 40 recusados =
> 50 compradores**, e estoque final **0**. As contas fecham. E, diferente da ingênua, esses
> números são **sempre os mesmos**, em qualquer rodada.

### Versão 2: lock pessimista (`FOR UPDATE`)

Travar a linha já na leitura:

```java
// ticket-catalog/.../domain/repository/TipoIngressoRepository.java:16
// SELECT ... FOR UPDATE: trava a linha até o fim da transação. Quem tentar ler do mesmo
// jeito espera, então a conferência do estoque nunca usa um valor já desatualizado.
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select t from TipoIngresso t where t.id = :id")
Optional<TipoIngresso> buscarParaReserva(@Param("id") UUID id);
```

`@Lock` **não segura nada sozinho**: ele só manda o Hibernate acrescentar `FOR UPDATE` ao
`SELECT`. Quem segura a linha é o banco, até o `COMMIT`. E só funciona em método de
**repositório** (consulta), nunca num método de service.

### Versão 3: operação atômica (`UPDATE` condicional)

Levar a regra para dentro do comando:

```java
// TipoIngressoRepository.java:22
// Confere e subtrai no mesmo comando: o banco avalia o WHERE já com a linha travada.
// Retorna as linhas afetadas: 0 significa que não havia estoque suficiente.
@Modifying
@Query("update TipoIngresso t set t.quantidadeDisponivel = t.quantidadeDisponivel - :quantidade "
     + "where t.id = :id and t.quantidadeDisponivel >= :quantidade")
int baixarEstoque(@Param("id") UUID id, @Param("quantidade") int quantidade);
```

```java
// ticket-catalog/.../app/service/EstoqueService.java:64
@Transactional
public void reservarAtomico(UUID tipoIngressoId, int quantidade) {
  int linhasAfetadas = tipoIngressoRepository.baixarEstoque(tipoIngressoId, quantidade);
  if (linhasAfetadas == 0) {
    // Só no caminho de recusa: distingue "não existe" de "acabou o estoque".
    if (!tipoIngressoRepository.existsById(tipoIngressoId)) throw new ResourceNotFoundException(...);
    throw new EstoqueInsuficienteException(...);   // [caderno] 0 = não havia estoque
  }
}
```

**Atômico** (de átomo, indivisível): conferir, subtrair e gravar viram **um passo só**, sem
intervalo para ninguém entrar. É o "A" de **ACID** (*Atomicity*) aplicado a um comando.

```mermaid
flowchart LR
    subgraph L["FOR UPDATE: trava LONGA"]
        L1["SELECT<br/>(trava)"] --> L2["Java confere"] --> L3["Java subtrai"] --> L4["UPDATE"] --> L5["COMMIT<br/>(solta)"]
    end
    subgraph A["UPDATE condicional: trava CURTA"]
        A1["UPDATE ... WHERE qtd >= n<br/>(trava, confere, grava)"] --> A2["COMMIT<br/>(solta)"]
    end
```

Repare que o `0` aqui faz o mesmo papel do `0` do `registrarSeNova` no capítulo 5: **linhas
afetadas como decisão de negócio**, em vez de exceção. É o mesmo truque, em outro problema.

## Qual escolher

| Opção | Veredito |
|-------|----------|
| `synchronized` / semáforo / canal | Descartar: só vale em uma réplica |
| `UPDATE` condicional | **Recomendada**: trava mínima, um comando, sem segunda fonte de verdade |
| `FOR UPDATE` | Correta; boa quando a regra é complexa demais para caber num SQL |
| `@Version` (lock otimista) | Correta, mas sob disputa alta quase todos falham e repetem |
| `DECR` no Redis | Rápida, mas cria **duas fontes de verdade** (Redis e Postgres) |
| `SERIALIZABLE` | Descartar: pesado e exige repetição em tudo |

Qual das duas corretas vence **sob carga real** é pergunta para o teste de carga (etapa 6 do
roteiro), não para a teoria.

## Como provamos
| Teste (`EstoqueConcorrenciaTest`) | Afirma |
|-----------------------------------|--------|
| Versão ingênua | Documenta a falha: com 50 compradores a venda **não fecha** com o estoque |
| `FOR UPDATE` | Vende exatamente 10, recusa 40, estoque final 0 |
| `UPDATE` condicional | O mesmo resultado, sempre |

**Este teste precisa do PostgreSQL de verdade**, porque o defeito vive no comportamento do
banco: um `@Mock` responderia o que o teste mandasse e não provaria nada (capítulo 8).

**Lacuna:** a lógica Java de `reservarAtomico` (os ramos 404, 409 e sucesso) caberia num
teste unitário com mock, e esse **ainda não existe**.

## O que ficou em aberto
- A reserva **não está ligada a nenhum endpoint**; só o teste a aciona (vem na saga, etapa 3
  do roteiro).
- Falta `@CacheEvict` na reserva: ela muda `quantidadeDisponivel`, e o cache do capítulo 2
  continuaria mostrando o estoque antigo.

## O que eu aprendi
1. Dado compartilhado + "ler, decidir, gravar" em passos separados = condição de corrida.
2. Resultado que **muda a cada rodada** é a assinatura do problema.
3. O banco garante cada comando; **juntar a decisão e a ação** é trabalho nosso.
4. Trava em memória só vale dentro de um processo; com réplicas, a trava vai para o banco.
5. Duas soluções corretas podem custar diferente: a diferença é o **tempo de trava**.

## Para fixar
<details><summary>1. Por que o <code>SELECT</code> comum deixa duas transações lerem o mesmo estoque?</summary>
Por causa do MVCC: leitura não trava. Cada transação enxerga uma cópia consistente sem
esperar ninguém — bom para desempenho, e é a brecha do check-then-act.
</details>

<details><summary>2. O que o <code>0</code> retornado por <code>baixarEstoque</code> significa?</summary>
Nenhuma linha atendeu ao <code>WHERE qtd &gt;= n</code>: não havia estoque suficiente (ou o
ingresso não existe). O service então distingue 404 de 409.
</details>

<details><summary>3. Por que duas réplicas quebram um <code>synchronized</code>?</summary>
Porque ele coordena threads de uma JVM, e cada réplica é outra JVM com memória própria. Elas
não enxergam o lock uma da outra.
</details>

---
Estado do roteiro: [`../roteiro-proximas-etapas.md`](../roteiro-proximas-etapas.md) (etapas 1 a 3)

Anterior: [6. Falhas e DLT](06-falhas-retentativas-e-dlt.md) · Próximo:
[8. Testes e próximos passos](08-testes-e-proximos-passos.md)
