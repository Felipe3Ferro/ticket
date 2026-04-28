# Guia — Como ler os logs do Spring Boot no terminal

Explica, campo por campo, o formato de log que aparece no terminal toda vez que você roda
`./gradlew bootRun` (ou qualquer aplicação Spring Boot). Quem define esse formato, o que
cada pedaço da linha significa, e por que algumas linhas (como o SQL do Hibernate) não
seguem esse padrão.

---

## 1. Quem define esse formato

O formato não é escolhido pela sua aplicação — ele vem de duas peças por trás:

1. **Logback**: o framework de log que o Spring Boot usa por padrão (por trás da
   anotação `@Slf4j` que você já usa em `EventoProducer`, `EventoConsumer`, etc. — o
   `@Slf4j` só gera um campo `log`, mas quem formata e imprime é o Logback).
2. **Spring Boot**: fornece um **padrão de formatação pronto** (definido dentro do
   próprio `spring-boot.jar`, num arquivo interno chamado `base.xml`), que é usado
   automaticamente, a não ser que você sobrescreva.

Você pode customizar esse formato no `application.yml`, com a propriedade
`logging.pattern.console`. Como o projeto não define essa propriedade hoje, está usando o
padrão de fábrica do Spring Boot — que é o que vamos destrinchar aqui.

---

## 2. Anatomia de uma linha de log — exemplo real

Peguei uma linha real do log deste projeto:

```
2026-07-17T14:29:24.848-03:00  INFO 53243 --- [ticket-catalog] [alog-producer-1] b.f.t.c.infra.messaging.EventoProducer   : Confirmado pelo Broker!
```

Separando campo por campo:

```
2026-07-17T14:29:24.848-03:00   ← data e hora, com fuso horário
  INFO                           ← nível do log
       53243                     ← PID (identificador do processo)
             ---                 ← separador fixo, sempre os mesmos 3 traços
                 [ticket-catalog] ← nome da aplicação (spring.application.name)
                                 [alog-producer-1] ← nome da thread (truncado)
                                                    b.f.t.c.infra.messaging.EventoProducer ← logger (classe que logou), abreviado
                                                                                          : Confirmado pelo Broker! ← a mensagem em si
```

Cada um desses campos vem de uma parte específica do **padrão de formatação** que o
Spring Boot usa por padrão:

```
%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %5p ${PID} --- [%15.15t] %-40.40logger{39} : %m%n
```

Vamos abrir cada símbolo desse padrão.

---

## 3. Campo por campo

### `%d{...}` — timestamp

```
2026-07-17T14:29:24.848-03:00
```

Data no formato ISO 8601 (ano-mês-dia, depois hora:minuto:segundo.milissegundo), seguido
do deslocamento de fuso horário (`-03:00`, horário de Brasília). É o horário exato em que
aquela linha específica foi impressa — cada linha tem o seu, por isso dá pra medir quanto
tempo passou entre uma etapa e outra (foi assim que a gente mediu, em conversas
anteriores, o tempo entre `"Tentando enviar..."` e `"Confirmado pelo Broker!"`).

### `%5p` — nível do log

```
INFO
```

O nível da mensagem: `TRACE`, `DEBUG`, `INFO`, `WARN` ou `ERROR`, em ordem crescente de
severidade. O `5` no padrão (`%5p`) significa "ocupe 5 caracteres" — por isso `INFO`
aparece com um espaço extra antes dele (`INFO` tem 4 letras, é preenchido pra caber em 5).
`DEBUG`/`ERROR` já têm 5 letras, não precisam de preenchimento.

O que determina **quais** níveis aparecem no seu terminal é a configuração
`logging.level.*` do `application.yml` — é a mesma configuração que a gente ajustou lá no
início do projeto (`logging.level.org.springframework.kafka: DEBUG`), pra fazer aparecer
linhas `DEBUG` que, por padrão, ficariam escondidas (o nível padrão do Spring Boot é
`INFO` — `DEBUG` e `TRACE` só aparecem se você pedir explicitamente).

### `${PID}` — identificador do processo

```
53243
```

O PID (Process ID) do processo Java rodando sua aplicação — o mesmo número que aparece se
você rodar `ps aux | grep java` no terminal. Útil quando você tem mais de uma instância da
aplicação rodando ao mesmo tempo e precisa saber qual log pertence a qual processo.

### `---` — separador fixo

Não significa nada — é só um separador visual, sempre igual, sem informação nenhuma.
Existe só pra facilitar a leitura visual da linha.

### `[%15.15t]` — nome da thread, truncado

```
[alog-producer-1]
```

Esse é o campo mais enganoso à primeira vista. `%15.15t` significa: **mostre o nome da
thread ocupando exatamente 15 caracteres** — se o nome for menor, preenche com espaço; se
for **maior**, corta, mantendo só os **últimos** 15 caracteres.

É por isso que você viu, em conversas anteriores, nomes de thread que pareciam
"cortados no meio":

| Nome real da thread | Como aparece no log (últimos 15 caracteres) |
|---|---|
| `ticket-catalog-producer-1` | `alog-producer-1` |
| `http-nio-8081-exec-5` | `nio-8081-exec-5` |
| `container#0-0-C-1` | `ntainer#0-0-C-1` |

Não é corrupção nem bug — é o formato de log cortando propositalmente o **início** do
nome pra manter a linha compacta, preservando o final (geralmente a parte mais
identificável, tipo o número da instância).

### `%-40.40logger{39}` — nome da classe que logou, abreviado

```
b.f.t.c.infra.messaging.EventoProducer
```

O nome completo da classe seria `br.ferro.ticket.catalog.infra.messaging.EventoProducer`
— longo demais pra cada linha de log. O Logback abrevia os pacotes, mantendo só a
**primeira letra** de cada segmento do pacote (`br` → `b`, `ferro` → `f`,
`ticket` → `t`, `catalog` → `c`), mas preserva o **nome da classe inteiro**
(`EventoProducer`), porque é a informação mais útil de "quem" gerou aquele log. O `{39}`
no padrão define o comprimento-alvo (39 caracteres) que o Logback tenta alcançar
abreviando pacotes; o `-40.40` preenche/trunca o campo inteiro pra 40 caracteres, mantendo
o alinhamento visual entre linhas.

### `:` — separador antes da mensagem

Só marca onde termina o "cabeçalho" da linha e começa o conteúdo de verdade.

### `%m%n` — a mensagem, e quebra de linha

```
Confirmado pelo Broker!
```

O texto que você efetivamente escreveu no código (`log.info("Confirmado pelo Broker!")`).
`%n` no fim do padrão é só a quebra de linha, pra próxima mensagem começar numa linha
nova.

---

## 4. Cores no terminal

Repare que, no seu terminal, essas linhas aparecem coloridas (nível `INFO` em verde,
`WARN` em amarelo, `ERROR` em vermelho, etc.). Isso vem do
`spring.output.ansi.enabled: always` que já está configurado no `application.yml` deste
projeto — ele ativa códigos de cor ANSI no padrão de log (os `%clr(...)` que envolvem cada
campo no padrão completo, omitidos aqui pra simplificar a explicação). Sem essa
configuração (ou rodando num terminal sem suporte a cores, como um arquivo de log salvo em
disco), as linhas aparecem sem cor, só texto puro.

---

## 5. O que os níveis de log significam, na prática

Do menos ao mais severo:

- **`TRACE`**: detalhe extremo, útil só pra depurar algo muito específico — raramente
  usado no dia a dia.
- **`DEBUG`**: informação útil pra desenvolvimento/depuração, mas ruído demais pra rodar
  sempre ligado em produção (foi o nível que a gente ligou explicitamente para
  `org.springframework.kafka`, pra ver o protocolo de consumo em detalhe).
- **`INFO`**: eventos normais e relevantes do funcionamento da aplicação — é o nível
  padrão do Spring Boot, o que aparece "sempre", sem configuração extra.
- **`WARN`**: algo que não é um erro, mas merece atenção (por exemplo, aquele aviso que
  já vimos: `spring.jpa.open-in-view is enabled by default`).
- **`ERROR`**: algo deu errado de verdade — geralmente vem acompanhado de um stack trace
  (a lista de chamadas de método que levou até a falha).

A propriedade `logging.level.<pacote-ou-classe>` no `application.yml` controla, por
pacote/classe, qual o nível **mínimo** que aparece. Configurar
`logging.level.org.springframework.kafka: DEBUG` não muda o nível das mensagens em si —
só permite que mensagens `DEBUG` daquele pacote específico passem a aparecer (por padrão,
elas existem no código do Spring Kafka, mas ficam ocultas, porque o nível raiz é `INFO`).

---

## 6. Nem toda linha no console segue esse formato

Um exemplo real, do próprio projeto: quando `spring.jpa.show-sql: true` está ativo, o
Hibernate imprime o SQL executado assim:

```
Hibernate:
    insert
    into
        evento
        (data_hora, descricao, local, nome, id)
    values
        (?, ?, ?, ?, ?)
```

Sem timestamp, sem nível, sem thread, sem nome de classe. Isso acontece porque
`show-sql` **não passa pelo Logback** — é uma configuração antiga do Hibernate que
escreve direto no `System.out`, como um `println` puro. Por isso essas linhas quebram o
padrão visual das demais — não é um log "estruturado" no mesmo sentido.

Se você quisesse ver o SQL **dentro** do formato estruturado normal (com timestamp,
thread, etc.), a alternativa seria usar o logger de verdade do Hibernate em vez do
`show-sql`:

```yaml
logging:
  level:
    org.hibernate.SQL: DEBUG
```

---

## 7. Exemplo comentado, linha a linha, de uma sequência real

Juntando tudo, esta sequência (do log real do projeto) mostra o producer enviando e o
consumer recebendo, e como cada campo se comporta entre threads diferentes:

```
2026-07-17T14:29:24.778-03:00  INFO 53243 --- [ticket-catalog] [  restartedMain] b.f.t.c.infra.messaging.EventoProducer   : Tentando enviar...
2026-07-17T14:29:24.848-03:00  INFO 53243 --- [ticket-catalog] [alog-producer-1] b.f.t.c.infra.messaging.EventoProducer   : Confirmado pelo Broker!
2026-07-17T14:29:24.850-03:00  INFO 53243 --- [ticket-catalog] [ntainer#0-0-C-1] b.f.t.c.infra.messaging.EventoConsumer   : 🔥 FINALMENTE RECEBI: ...
```

- As três linhas compartilham o **mesmo PID** (`53243`) — é o mesmo processo Java, a
  aplicação inteira.
- As **threads mudam**: `restartedMain` (a thread principal da aplicação, que chamou
  `enviar()`), depois `alog-producer-1` (a thread interna do cliente Kafka que processa a
  confirmação assíncrona — lembra do `.whenComplete(...)`?), depois `ntainer#0-0-C-1` (a
  thread do container do listener Kafka, que efetivamente executa o `@KafkaListener`).
- Isso confirma, só olhando o campo de thread, que `enviar()` **não bloqueia**: a thread
  principal dispara e segue; quem recebe a confirmação depois é uma thread
  **completamente diferente**, criada e gerenciada pelo próprio cliente Kafka.

---

*Guia focado no formato de log padrão do Spring Boot (via Logback), usando exemplos reais
capturados deste projeto. Ver também [`kafka-cheatsheet.md`](kafka-cheatsheet.md) e
[`arquitetura/kafka.md`](arquitetura/kafka.md) para o conteúdo específico do Kafka
dentro desses mesmos logs.*
