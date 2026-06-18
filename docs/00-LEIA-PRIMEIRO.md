# Por onde começar a ler os docs

Leitura total: cerca de 20 minutos para entender a plataforma (itens 1 a 3). O resto é
consulta. Cada informação vive em **um único arquivo** — antes de explicar um conceito,
procure se ele já existe e coloque um link.

A pasta `docs/` é da plataforma inteira. O problema de cada decisão de arquitetura (o
porquê) e a solução real implementada (diagramas, tabelas, código) vivem juntos, capítulo a
capítulo, no caderno de estudo abaixo — não há uma pasta `arquitetura/` separada.

## Spring

| Arquivo | Para quê |
|---------|----------|
| [`spring-basico.md`](spring-basico.md) | **Antes de tudo**: o que é um bean, singleton e os outros escopos. |

## Caderno de estudo

| Arquivo | Para quê |
|---------|----------|
| [`caderno/00-indice.md`](caderno/00-indice.md) | A história do projeto em ordem: cache, Kafka, Outbox, idempotência, DLT e estoque. Cada capítulo junta o problema, o laboratório que o faz acontecer na tela e o código que o resolve. **Comece por aqui**, pelo índice: ele monta a bancada usada por todos os capítulos. |

Cada capítulo é uma pasta com o texto (`.md`) e uma versão visual (`visual.html`, abra no
navegador): pouco texto e uma bolinha percorrendo o fluxo, passo a passo. O índice tem o link
das duas versões de cada capítulo.

Os laboratórios ficam **dentro** dos capítulos — derrubar o Kafka é o capítulo 7, provocar
duplicata é o 8, ligar `SIMULAR_FALHA` e ver a DLT é o 9. Não há roteiro prático separado.

## Consulta

| Arquivo | Para quê |
|---------|----------|
| [`guia-de-testes.md`](guia-de-testes.md) | As anotações e os métodos para escrever um teste: `@Test`, `@BeforeEach`, `@Mock`, `executeWithoutResult` e outros, com exemplos do projeto. |
| [`testes-com-docker.md`](testes-com-docker.md) | Como funcionam o `PostgresDescartavel` e o `RedisDescartavel`: Testcontainers, `@ServiceConnection`, `@TestConfiguration` e como criar outro. |

## Roteiro

| Arquivo | Para quê |
|---------|----------|
| [`roteiro-proximas-etapas.md`](roteiro-proximas-etapas.md) | Próximas etapas do projeto, passo a passo: estoque atômico, pedido, saga, métricas, carga. |
| [`roteiro-plataforma-kubernetes.md`](roteiro-plataforma-kubernetes.md) | Etapas 10 e 11: a plataforma em um cluster Kubernetes local (`kind`) e o que o Spring Cloud ainda acrescenta. |

## Comandos

Os comandos de infraestrutura, serviços e testes ficam no `Makefile` da raiz: `make help`
lista todos.
