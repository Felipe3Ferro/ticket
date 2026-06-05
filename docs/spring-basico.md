# Spring: o que saber antes de tudo

O que é um bean, o que é um singleton e o erro que isso pode causar. Leia antes do caderno.

## O que é um bean

É um objeto (uma instância) que o **Spring cria e guarda para você**.

Sem Spring, você escreve o `new`:

```java
EventoService service = new EventoService(repository, mapper);
```

Com Spring, você não escreve. Ele faz o `new` quando a aplicação sobe, guarda o objeto e entrega
para quem precisar: o `EventoController` pede um `EventoService` no construtor e recebe.

## Como algo vira um bean

| A classe é | Você faz | Exemplo |
|------------|----------|---------|
| Sua | Põe a anotação em cima da classe | `@Service`, `@RestController` |
| De uma biblioteca | Escreve um método com `@Bean` que devolve o objeto | O `PostgreSQLContainer` do [PostgresDescartavel](testes-com-docker.md) |

## Quantas instâncias existem

Isso se chama **escopo**, e se muda com a anotação `@Scope`.

| Escopo | Quantas instâncias | Quando usar | Exemplo |
|--------|--------------------|-------------|---------|
| `singleton` | **Uma** para a aplicação inteira. É o padrão | O objeto não guarda dado de ninguém. Quase sempre | `EventoService` |
| `prototype` | Uma nova cada vez que alguém pede | O objeto guarda dado enquanto trabalha e não pode ser dividido. Raro | Um montador de relatório |
| `request` | Uma por requisição HTTP | O dado só vale durante aquela requisição | Quem fez a chamada |
| `session` | Uma por sessão de usuário | O dado vale enquanto o usuário está logado. Raro em API REST | Carrinho de compras |

Neste projeto **todos os services, controllers e repositories são singleton**.

Pegadinha: um `prototype` injetado dentro de um singleton é pedido **uma vez só**, quando o
singleton é criado. Acaba sendo sempre o mesmo objeto.

## O erro para nunca cometer

Guardar o dado de uma requisição num atributo de um singleton.

```java
@Service
class PedidoService {
  private String comprador;   // ERRADO: este campo é um só para todos os usuários
}
```

O que acontece:

1. João compra: `comprador = "João"`
2. Antes de o pedido dele terminar, Maria compra: `comprador = "Maria"`
3. O pedido do João continua, lê o `comprador` e encontra **"Maria"**
4. O ingresso do João sai no nome da Maria

O certo é o dado vir por **parâmetro do método** (`comprar(String comprador)`), porque cada
chamada tem os seus parâmetros. Atributo de service é só para outros beans, como o repository.

---
Relacionados: [Índice do caderno](caderno/00-indice.md) · [Guia de testes](guia-de-testes.md) ·
[Testes com banco descartável](testes-com-docker.md)
