# O pedidos caiu e eu não consegui criar um evento

*Capítulo 5 de 11 · 5 min de leitura · só precisa do Docker aberto*

Até aqui, tudo acontecia dentro do catálogo. Este capítulo mostra o que quebra quando ele
precisa **avisar outro serviço**, e faz isso do jeito mais óbvio: uma chamada HTTP. Essa versão
existe apenas num teste, para o erro poder ser visto. A solução está no
[capítulo 6](../06-mensageria-e-kafka/06-mensageria-e-kafka.md).

- - -

## A ideia óbvia

O pedidos precisa saber que um evento nasceu. Então o catálogo grava o evento, chama o pedidos
e espera a resposta:

```java
// ChamadaDiretaComErroTest — criarEvento
transacao.executeWithoutResult(status -> {
  eventoRepository.saveAndFlush(evento);   // 1. INSERT no banco do catálogo
  chamarApiDePedidos(urlDoPedidos);        // 2. POST no pedidos, e ESPERA
});                                        // 3. COMMIT, só se o 2 deu certo
```

É como ligar para alguém: a conversa só acontece se a outra pessoa atender, e você fica parado
até ela desligar.

## Problema 1: o pedidos está fora do ar

```mermaid
sequenceDiagram
    participant U as Usuário
    participant C as Catálogo
    participant DB as ticketdb
    participant P as Pedidos
    U->>C: POST criar evento
    C->>DB: BEGIN + INSERT evento X
    Note over DB: X pendente
    C->>P: POST aviso
    P--xC: connection refused
    C->>DB: ROLLBACK
    Note over DB: X não existe
    C--xU: erro
```

O banco estava bem. O catálogo estava bem. O `INSERT` funcionou. O evento se perdeu porque
**outro** programa estava desligado.

## Problema 2: o pedidos está lento

```mermaid
sequenceDiagram
    participant U as Usuário
    participant C as Catálogo
    participant DB as ticketdb
    participant P as Pedidos
    U->>C: POST criar evento (0 ms)
    C->>DB: BEGIN + INSERT evento X
    C->>P: POST aviso
    Note over C,P: 2000 ms esperando<br/>transação aberta, conexão do banco presa
    P-->>C: 200
    C->>DB: COMMIT
    C-->>U: resposta (~2100 ms)
```

Nada falhou, e mesmo assim:

- o usuário esperou o tempo do pedidos;
- uma conexão com o banco ficou **presa e sem fazer nada** por 2 s. O número de conexões é
  limitado (10 por padrão no HikariCP, o pool do Spring): com 10 criações assim ao mesmo tempo,
  a 11ª requisição que precisar do banco entra na fila.

## Problema 3: chega mais um interessado

Agora três serviços querem saber dos eventos, e o catálogo avisa um por um:

```java
salvar(evento);
avisarPedidos(evento);        // responde em 1 s
avisarNotificacoes(evento);   // responde em 2 s
avisarRelatorios(evento);     // responde em 3 s
```

Isso traz três problemas:

**1. O tempo soma.** Cada chamada só começa quando a anterior termina:

```mermaid
sequenceDiagram
    participant C as Catálogo
    participant P as Pedidos
    participant N as Notificações
    participant R as Relatórios
    C->>P: aviso (0 s)
    P-->>C: 200 (1 s)
    C->>N: aviso (1 s)
    N-->>C: 200 (3 s)
    C->>R: aviso (3 s)
    R-->>C: 200 (6 s)
    Note over C: o usuário esperou 6 s
```

**2. Basta um cair.** Pedidos e notificações estão no ar, só relatórios caiu. Mesmo assim o
evento não é criado:

```mermaid
sequenceDiagram
    participant C as Catálogo
    participant DB as ticketdb
    participant P as Pedidos
    participant N as Notificações
    participant R as Relatórios
    C->>DB: BEGIN + INSERT evento X
    C->>P: aviso
    P-->>C: 200
    C->>N: aviso
    N-->>C: 200
    C->>R: aviso
    R--xC: connection refused
    C->>DB: ROLLBACK
    Note over DB: X não existe<br/>(e pedidos e notificações já foram avisados dele)
```

**3. Serviço novo mexe no catálogo.** Se amanhã nascer o serviço de marketing, alguém precisa
abrir o código do catálogo, escrever `avisarMarketing(evento)` e fazer deploy dele, sem que nada
tenha mudado nos eventos em si.

## Reproduzindo

O [`ChamadaDiretaComErroTest`](../../../ticket-catalog/src/test/java/br/ferro/ticket/catalog/app/service/ChamadaDiretaComErroTest.java)
usa um Postgres descartável (Testcontainers) e um pedidos falso, um servidor HTTP que o teste liga, desliga e atrasa:

```bash
cd ticket-catalog && ./gradlew test --tests '*.ChamadaDiretaComErroTest' -i | grep LAB
```

```
[LAB] pedidos lento: criar o evento levou 2146 ms
[LAB] pedidos fora do ar: existeNoBanco=false
```

| Teste | O pedidos está | Resultado |
|-------|----------------|-----------|
| `criarEvento_shouldSave_whenOrdersIsUp` | No ar | Evento criado (controle) |
| `criarEvento_shouldLoseEvent_whenOrdersIsDown` | Desligado | Exceção, e o evento **não está no banco** |
| `criarEvento_shouldBeSlow_whenOrdersIsSlow` | Atrasado 2 s | Evento criado, em **mais de 2 s** |

O problema 3 não tem teste: ele é de manutenção do código.

## O que levar

- Numa chamada síncrona, a disponibilidade do outro serviço vira a sua.
- A lentidão dele também, e ela prende recursos seus.
- O catálogo não precisa da **resposta** do pedidos. Ele só precisa que o pedidos **fique
  sabendo**, mais cedo ou mais tarde. É essa diferença que o próximo capítulo explora.

---
Anterior: [O leitor atrasado grava onde ninguém lê](../04-solucoes-do-cache/04-solucoes-do-cache.md) · Próximo:
[O tópico que ninguém lê](../06-mensageria-e-kafka/06-mensageria-e-kafka.md)
