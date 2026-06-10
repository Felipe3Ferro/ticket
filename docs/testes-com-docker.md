# Testes com banco descartável

Como os testes ganham um Postgres e um Redis só deles, e o que é cada anotação. As outras
ferramentas de teste estão no [guia de testes](guia-de-testes.md).

## A ideia

O **Testcontainers** é uma biblioteca Java que liga e desliga containers Docker sozinha. Quando
você roda o teste:

1. Ela liga um Postgres novo e vazio no Docker
2. O Spring se conecta nele, e o Flyway cria as tabelas
3. O teste roda, grava o que quiser
4. O container é apagado, com tudo que foi gravado

O seu banco de desenvolvimento nem fica sabendo.

## O arquivo, parte por parte

O [PostgresDescartavel](../ticket-catalog/src/test/java/br/ferro/ticket/catalog/PostgresDescartavel.java)
é só isto:

```java
@TestConfiguration(proxyBeanMethods = false)
public class PostgresDescartavel {

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:15-alpine");
  }
}
```

| Parte | O que quer dizer |
|-------|------------------|
| `@TestConfiguration` | "Spring, só leia esta classe quando um teste pedir" (explicado abaixo) |
| `proxyBeanMethods = false` | Detalhe de desempenho: diz ao Spring que um `@Bean` daqui não chama o outro. Pode ignorar por enquanto |
| `@Bean` | "Spring, chame este método e cuide do objeto que ele devolve". É o Spring que liga e desliga o container |
| `@ServiceConnection` | "Spring, **conecte-se neste container**" (explicado abaixo) |
| `PostgreSQLContainer` | Classe do Testcontainers que sabe subir um Postgres |
| `"postgres:15-alpine"` | A imagem do Docker. É a mesma do nosso `docker-compose.yml` |

## O que o `@TestConfiguration` faz

O `@Bean` ali em cima é uma instrução para o Spring: "ligue um Postgres no Docker". Mas o Spring
só obedece se **ler essa classe**. O `@TestConfiguration` diz: **não leia esta classe sozinho,
só quando um teste pedir**. E o teste pede com o `@Import`.

Temos dois testes. Um pede, o outro não:

```java
@SpringBootTest
@Import(PostgresDescartavel.class)   // pediu
class EstoqueTest { }

@SpringBootTest
                                     // não pediu
class OutroTest { }
```

| Ao rodar | O Spring lê o `PostgresDescartavel`? | Sobe container? | O teste grava onde? |
|----------|--------------------------------------|-----------------|---------------------|
| `EstoqueTest` | Sim | Sim | No Postgres descartável |
| `OutroTest` | Não | Não | No seu banco local |

É isso que "só vale no teste que importar" queria dizer.

## O que o `@ServiceConnection` faz

O container sobe numa **porta sorteada**, diferente a cada vez. Sem essa anotação, o Spring leria
o `application.yml` e iria no seu banco de sempre, o `localhost:5432`.

Com ela, o Spring pergunta ao container: qual a sua porta, usuário e senha? E usa essas
respostas no lugar das do `application.yml`. Você não escreve URL nenhuma.

## O do Redis, o que muda

O [RedisDescartavel](../ticket-catalog/src/test/java/br/ferro/ticket/catalog/RedisDescartavel.java)
é igual, com três diferenças:

| Parte | Por quê |
|-------|---------|
| `GenericContainer` | Não usamos uma classe pronta de Redis. Esta é a genérica, sobe qualquer imagem |
| `withExposedPorts(6379)` | Como é genérica, ela não sabe a porta do Redis. 6379 é a porta dele |
| `@ServiceConnection(name = "redis")` | Como é genérica, o Spring não adivinha o que tem dentro. O `name` conta que é um Redis |

## Como usar num teste

Uma linha embaixo do `@SpringBootTest`:

```java
@SpringBootTest
@Import({PostgresDescartavel.class, RedisDescartavel.class})
class MeuTest {
```

`@Import` quer dizer "traga essas configurações para este teste". Ponha só o que o teste precisa.

## Como criar um para outra coisa

1. Adicione a dependência no `build.gradle`, com `testImplementation`
2. Copie o `PostgresDescartavel` e troque a classe do container e a imagem
3. Deixe o `@ServiceConnection` em cima
4. Ponha a classe nova no `@Import` do teste

As duas dependências que já estão no nosso `build.gradle`:

| Dependência | O que traz |
|-------------|-----------|
| `spring-boot-testcontainers` | O `@ServiceConnection` |
| `testcontainers-postgresql` | O `PostgreSQLContainer` (e o `GenericContainer` vem junto) |

## Cuidados

- O **Docker precisa estar aberto**. O `make infra-up` não.
- Esqueceu o `@Import`? O teste vai no **seu banco local**, sem avisar.
- Na primeira vez demora mais, porque o Docker baixa a imagem.
- O `ticket-orders` tem o **próprio** `PostgresDescartavel`, porque os serviços não compartilham código.

---
Relacionados: [Guia de testes](guia-de-testes.md) ·
[O mapa do que não é provado](caderno/11-testes-e-proximos-passos/11-testes-e-proximos-passos.md)
