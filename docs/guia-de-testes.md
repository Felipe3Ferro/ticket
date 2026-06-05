# O que usar para escrever um bom teste

As anotações e os métodos que aparecem nos testes deste projeto. O que está e o que não está
testado fica no [capítulo 11](caderno/11-testes-e-proximos-passos.md).

## Resumo

### Montar o teste

| Ferramenta | Para que serve |
|------------|----------------|
| `@Test` | Marca o método que é um teste |
| `@DisplayName` | Nome legível: "Deve [comportamento] quando [condição]" |
| `@BeforeEach` | Roda **antes** de cada teste: preparar |
| `@AfterEach` | Roda **depois** de cada teste, mesmo se ele falhar: limpar |

### Escolher o que é real e o que é falso

| Ferramenta | Para que serve |
|------------|----------------|
| `@ExtendWith(MockitoExtension.class)` | Teste sem Spring, só com mocks. Rápido |
| `@SpringBootTest` | Sobe a aplicação de verdade |
| `@Import(PostgresDescartavel.class)` | Dá ao teste um Postgres no Docker, jogado fora no fim. Sem isso ele usa o seu banco local |
| `@ServiceConnection` | Faz o Spring se conectar no container do teste |
| `@WebMvcTest` | Sobe só a camada web, para testar o controller |
| `@Mock` | Objeto falso, por exemplo um banco falso |
| `@InjectMocks` | Cria a classe testada com os `@Mock` dentro |
| `@MockitoBean` | Objeto falso dentro de um teste **com Spring** |
| `@MockitoSpyBean` | Objeto **verdadeiro**, em que você troca só o que quiser (espião) |
| `@Autowired` | Pede ao Spring o objeto real |
| `@Qualifier` | Escolhe qual objeto, quando existem dois do mesmo tipo |
| `@EmbeddedKafka` | Sobe um Kafka em memória, só para o teste |
| `@DirtiesContext` | Joga fora a aplicação do Spring depois do teste |

### Dizer o que o mock faz

| Ferramenta | Para que serve |
|------------|----------------|
| `when(...).thenReturn(x)` | Quando chamarem, devolva `x` |
| `when(...).thenThrow(erro)` | Quando chamarem, lance `erro` |
| `doThrow(erro).when(...)` | O mesmo, para método `void` |
| `doAnswer(...).when(...)` | Quando chamarem, rode **o seu código** |
| `callRealMethod()` | Dentro do `doAnswer`: chama o método verdadeiro |
| `any()` | Qualquer argumento serve |
| `eq(id)` | Só se o argumento for esse `id` |

### Conferir o que o código fez com o mock

| Ferramenta | Para que serve |
|------------|----------------|
| `verify(mock).save(x)` | Confere que o `save` foi chamado |
| `verify(mock, never()).save(x)` | Confere que **não** foi chamado |
| `@Captor` / `ArgumentCaptor` | Cria o capturador, que guarda o que o código mandou ao mock |
| `captor.capture()` | Vai dentro do `verify`: "guarde o que veio aqui" |
| `captor.getValue()` | "Me dê o que você guardou" |

O captor é o menos óbvio, então aqui um exemplo ajuda:

```java
verify(eventoRepository).save(captor.capture()); // guarda o Evento que o service tentou salvar
Evento salvo = captor.getValue();                // pega esse Evento
assertThat(salvo.getNome()).isEqualTo("Show");   // confere por dentro
```

### Conferir o resultado

| Ferramenta | Passa quando |
|------------|--------------|
| `assertThat(x).isEqualTo(y)` | `x` é igual a `y` |
| `.isTrue()` / `.isFalse()` | É `true` / `false` |
| `.isNull()` / `.isNotNull()` | É `null` / não é `null` |
| `.isInstanceOf(X.class)` | É um objeto da classe `X` |
| `.hasSize(3)` | A lista tem 3 itens |
| `.contains(x)` | A lista tem o `x` |
| `.isGreaterThanOrEqualTo(10)` | É 10 ou mais |
| `.as("texto")` | Não confere nada: é o texto que aparece se falhar |
| `assertThatThrownBy(...)` | O código **lança** exceção |
| `.hasMessageContaining("x")` | A mensagem da exceção tem o texto `x` |
| `assertThatCode(...).doesNotThrowAnyException()` | O código **não** lança nada |
| `assertTrue(x)` / `assertNotNull(x)` | O mesmo, no estilo antigo do JUnit |

### Banco e transação

| Ferramenta | Para que serve |
|------------|----------------|
| `executeWithoutResult` | Roda o bloco numa transação: chegou ao fim é commit, deu exceção é rollback |
| `execute` | O mesmo, mas o bloco **devolve um valor** |
| `status.setRollbackOnly()` | Força o rollback no fim, mesmo sem exceção |
| `saveAndFlush` | Salva e manda o `INSERT` ao banco **na hora**. O `save` pode esperar até o commit |

### Várias threads

| Ferramenta | Para que serve |
|------------|----------------|
| `CompletableFuture.supplyAsync` | Roda o código **em outra thread** |
| `join()` / `get()` | Espera a outra thread terminar e pega o resultado |
| `ExecutorService` | Um grupo de threads, para disparar 50 compradores de uma vez |
| `CountDownLatch` | Um portão: `await()` espera abrir, `countDown()` abre |
| `AtomicInteger` | Contador seguro entre threads. `incrementAndGet()` soma 1 |
| `AtomicBoolean` | `true`/`false` seguro entre threads. `getAndSet(false)` lê e troca num passo só |

### Controller

| Ferramenta | Para que serve |
|------------|----------------|
| `mockMvc.perform(...)` | Faz o `GET`, `POST` ou `DELETE` |
| `andExpect(...)` | Uma conferência sobre a resposta |
| `status().isOk()` | O HTTP foi 200. Há também `isCreated()`, `isBadRequest()`, `isNotFound()` |
| `jsonPath("$.nome")` | O campo `nome` do JSON da resposta |
| `containsString("x")` | O texto contém `x` |

## Mock ou banco de verdade?

- Quero provar um `if` do meu service: **mock**.
- Quero provar rollback, lock, concorrência ou cache: **de verdade**.

Se quem faz a coisa acontecer é o banco, um mock não prova nada.

## Os três passos de todo teste

1. **Arrange**: preparar os dados e os mocks
2. **Act**: chamar o que está sendo testado
3. **Assert**: conferir o resultado

---
Relacionados: [Índice do caderno](caderno/00-indice.md) ·
[O mapa do que não é provado](caderno/11-testes-e-proximos-passos.md)
