# Vendi 50 ingressos de um estoque de 10

*Capítulo 10 de 11 · 9 min de leitura · só precisa do Docker aberto — este roda por teste*

Este é o problema que dá nome à plataforma. Tudo nos capítulos anteriores foi sobre mover
informação entre sistemas; aqui o assunto é muita gente querendo a mesma coisa no mesmo
instante.

A saída que abriu este capítulo para mim foi uma linha só, e ela não faz sentido nenhum:

```
[LAB] vendidos=50 recusados=0 estoqueFinal=3 (inicial=10)
```

- - -

O `EstoqueConcorrenciaTest` dispara 50 compradores ao mesmo tempo — um `CountDownLatch`
funciona como tiro de largada, para que todos partam juntos de verdade — disputando 10
ingressos. Rodei só a versão ingênua:

```bash
cd ticket-catalog
./gradlew cleanTest test --tests '*EstoqueConcorrenciaTest.reservarIngenuo*' -i | grep "\[LAB\]"
```

O `-i` é necessário: sem ele o Gradle esconde o `System.out` dos testes e você não vê nada.

```
[LAB] vendidos=50 recusados=0 estoqueFinal=3 (inicial=10)
```

Rodei de novo. E de novo.

```
[LAB] vendidos=50 recusados=0 estoqueFinal=8 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=5 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=5 (inicial=10)
```

Três absurdos empilhados numa linha. Cinquenta vendidos de um estoque de dez, com **ninguém
recusado**. Estoque final 3 — ou seja, ainda sobrou estoque *depois* de vender cinco vezes o
que existia, e 50 + 3 não dá 10 de jeito nenhum. E o número muda a cada execução: 3, 8, 5, 5.

Esse último é o retrato de uma **race condition**: o resultado depende de quem chegou primeiro,
e ninguém controla isso. É o pior tipo de bug que existe, porque ele passa no teste manual. Um
comprador por vez, na sua máquina, funciona perfeitamente.

## Ler, conferir, gravar

A causa é a primeira ideia que qualquer um tem, e está escrita de propósito no código:

```java
// ticket-catalog/.../app/service/EstoqueService.java
// ⚠️ Ingênuo de propósito (etapa 1 do roteiro): lê, confere em Java, subtrai e grava.
@Transactional
public void reservarIngenuo(UUID tipoIngressoId, int quantidade) {
  baixar(tipoIngressoRepository.findById(tipoIngressoId), tipoIngressoId, quantidade); // 1. lê
}

private void baixar(Optional<TipoIngresso> lido, UUID id, int quantidade) {
  TipoIngresso tipo = lido.orElseThrow(() -> naoEncontrado(id));
  if (tipo.getQuantidadeDisponivel() < quantidade) {                          // 2. confere
    throw semEstoque(id);
  }
  tipo.setQuantidadeDisponivel(tipo.getQuantidadeDisponivel() - quantidade);  // 3. subtrai
  tipoIngressoRepository.save(tipo);                                          // 4. grava
}
```

Com um comprador por vez, correto. Com dois ao mesmo tempo, o passo 2 confere um valor que já
está velho:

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

O erro se chama race condition do tipo *check-then-act*, e o efeito no dado é o *lost update*.
A pergunta que denuncia o risco em qualquer sistema é: **entre eu ler e eu gravar, alguém pode
ter mudado o dado?**

E o banco não protege contra isso sozinho, o que me surpreendeu. Cada comando é atômico, sim, e
dois `UPDATE` na mesma linha esperam um ao outro. Mas o `SELECT` comum **não trava nada**,
porque o PostgreSQL usa MVCC: cada transação enxerga uma cópia consistente e quem lê não
bloqueia quem escreve. Isso é ótimo para desempenho e é exatamente a brecha.

Mais fundo ainda: o banco não tem como saber que o `UPDATE qtd = 0` do comprador B nasceu de
uma leitura velha. Para ele, aquele comando é perfeitamente válido. A regra "não vender sem
estoque" está no Java, e o banco só vê comandos soltos chegando.

## Por que `synchronized` não salva

O reflexo seguinte é pôr um `synchronized` no método. Para entender por que não serve, três
palavras precisam ficar separadas:

| Termo | O que é | Memória |
|-------|---------|---------|
| **Thread** | Linha de execução dentro de uma JVM | Compartilhada com as outras threads **da mesma JVM** |
| **Processo (JVM)** | Um programa Java rodando | Própria, isolada |
| **Instância / réplica** | Um processo rodando o mesmo projeto (8081 e 8083 são duas) | Cada uma tem a sua |

`synchronized`, `Semaphore` e o canal do Go coordenam threads **de um processo**. Com duas
réplicas atrás de um balanceador — que é o normal em alta carga, e é o ponto inteiro de ter
alta carga — cada uma tem o seu próprio lock, e as duas vendem o último ingresso com a
consciência tranquila. A trava precisa ficar onde todas as réplicas enxergam: no banco.

E tem uma ironia aqui que vale admitir. O teste deste capítulo usa 50 threads de **uma** JVM,
então ali um `synchronized` funcionaria. Ele passaria no teste e quebraria em produção — o que
faz dele um exemplo melhor de "teste que engana" do que de solução.

## As duas versões que funcionam

```bash
./gradlew cleanTest test --tests '*EstoqueConcorrenciaTest' -i | grep "\[LAB\]"
```

```
[LAB] com lock: vendidos=10 recusados=40 estoqueFinal=0 (inicial=10)
[LAB] atomico: vendidos=10 recusados=40 estoqueFinal=0 (inicial=10)
[LAB] vendidos=50 recusados=0 estoqueFinal=3 (inicial=10)
```

Dez vendidos mais quarenta recusados dão os cinquenta compradores, e o estoque final é zero. As
contas fecham. E, diferente da versão ingênua, esses números são **sempre os mesmos**, em
qualquer rodada — é essa estabilidade, mais do que o valor em si, que prova que a corrida
acabou.

A primeira saída é travar a linha já na leitura:

```java
// ticket-catalog/.../domain/repository/TipoIngressoRepository.java:16
// SELECT ... FOR UPDATE: trava a linha até o fim da transação. Quem tentar ler do mesmo
// jeito espera, então a conferência do estoque nunca usa um valor já desatualizado.
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select t from TipoIngresso t where t.id = :id")
Optional<TipoIngresso> buscarParaReserva(@Param("id") UUID id);
```

O `@Lock` **não segura nada sozinho** — ele só manda o Hibernate acrescentar `FOR UPDATE` ao
`SELECT`. Quem segura a linha é o banco, e segura até o `COMMIT`. E isso só funciona em método
de repositório; num método de service a anotação é ignorada em silêncio.

A segunda saída é levar a regra para dentro do comando:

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
// ticket-catalog/.../app/service/EstoqueService.java:40
@Transactional
public void reservarAtomico(UUID tipoIngressoId, int quantidade) {
  if (tipoIngressoRepository.baixarEstoque(tipoIngressoId, quantidade) == 0) {
    // Só no caminho de recusa: distingue "não existe" de "acabou o estoque".
    throw tipoIngressoRepository.existsById(tipoIngressoId)
        ? semEstoque(tipoIngressoId)
        : naoEncontrado(tipoIngressoId);
  }
}
```

**Atômico**, de átomo, indivisível: conferir, subtrair e gravar viram um passo só, sem intervalo
para ninguém entrar no meio. É o "A" de ACID aplicado a um comando. E a diferença prática entre
as duas soluções é o **tempo de trava**:

```mermaid
flowchart LR
    subgraph L["FOR UPDATE: trava LONGA"]
        L1["SELECT<br/>(trava)"] --> L2["Java confere"] --> L3["Java subtrai"] --> L4["UPDATE"] --> L5["COMMIT<br/>(solta)"]
    end
    subgraph A["UPDATE condicional: trava CURTA"]
        A1["UPDATE ... WHERE qtd >= n<br/>(trava, confere, grava)"] --> A2["COMMIT<br/>(solta)"]
    end
```

**As duas estão certas**: dá para escolher uma ou outra. O teste prova as duas com os mesmos
números (10 vendidos, 40 recusados, estoque 0). A escolha é de custo, não de correção:

| | `reservarComLock` | `reservarAtomico` |
|---|---|---|
| Como protege | `SELECT ... FOR UPDATE` trava a linha; o Java confere e grava | O `WHERE qtd >= n` confere dentro do próprio `UPDATE` |
| Comandos no banco | 2 (`SELECT` + `UPDATE`) | 1 |
| Tempo de trava | Do `SELECT` ao commit, com o Java no meio | Do `UPDATE` ao commit, sem nada no meio |
| Sob carga | Fila maior | Fila menor |
| Se outro código gravar sem travar | Quebra: a proteção depende de todos usarem `FOR UPDATE` | Continua certo |
| Quando escolher | Regra complexa demais para caber num SQL | Regra simples como "tem estoque?" (o nosso caso) |

E repare no que aquele `0` está fazendo. É o mesmíssimo papel do `0` do `registrarSeNova` no
capítulo 8: **linhas afetadas como decisão de negócio**, em vez de exceção. Dois problemas que
não têm nada em comum — duplicata de mensagem e venda concorrente — resolvidos pelo mesmo
truque. Foi a conexão mais útil que eu tirei deste caderno.

Entre as opções que existem, o veredito:

| Opção | Veredito |
|-------|----------|
| `synchronized` / semáforo / canal | Descartar: só vale em uma réplica |
| `UPDATE` condicional | **Correta**, a recomendada para o nosso caso (tabela acima) |
| `FOR UPDATE` | **Correta**, a alternativa para regra complexa (tabela acima) |
| `@Version` (lock otimista) | Correta, mas sob disputa alta quase todos falham e repetem |
| `DECR` no Redis | Rápida, mas cria **duas fontes de verdade** (Redis e Postgres) |
| `SERIALIZABLE` | Descartar: pesado e exige repetição em tudo |

Qual das duas corretas ganha sob carga real é pergunta para o teste de carga, etapa 6 do
roteiro, e não para a teoria.

- - -

Este é o capítulo com a melhor prova automatizada do caderno, e por um motivo: o
`EstoqueConcorrenciaTest` tem um teste que **documenta a falha**, não só a correção. A versão
ingênua está lá, rodando, provando que a venda não fecha. É raro e é valioso.

Ele precisa do PostgreSQL de verdade, porque o defeito vive no comportamento do banco — um
`@Mock` responderia o que o teste mandasse e não provaria absolutamente nada. Isso volta no
capítulo 11.

Fica uma lacuna: a lógica Java de `reservarAtomico`, com os ramos de 404, de 409 e de sucesso,
caberia num teste unitário com mock, e esse ainda não existe.

E duas pontas soltas que são mais graves que a lacuna. A reserva **não está ligada a nenhum
endpoint** — só o teste a aciona, e ligar isso é a etapa 3 do roteiro, na saga. E falta
`@CacheEvict` na reserva: ela muda `quantidadeDisponivel`, então o cache do capítulo 3
continuaria servindo o estoque antigo. Que é precisamente o aviso que o capítulo 3 deixou: a
quantidade de ingressos não deveria ser lida de um cache comum.

---
Estado do roteiro: [`roteiro-proximas-etapas.md`](../../roteiro-proximas-etapas.md) (etapas 1 a 3)

Anterior: [Silent Failure (falha silenciosa)](../09-falhas-retentativas-e-dlt/09-falhas-retentativas-e-dlt.md) · Próximo:
[O mapa honesto do que não é provado](../11-testes-e-proximos-passos/11-testes-e-proximos-passos.md)
