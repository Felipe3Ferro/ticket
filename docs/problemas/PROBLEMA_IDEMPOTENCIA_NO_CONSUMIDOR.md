# Problema: Idempotência no consumidor (marcar "já processei" na hora errada)

Estado: **resolvido no `ticket-orders`** (2026-10-22). A implementação está em
[../arquitetura/ticket-orders/consumer.md](../arquitetura/ticket-orders/consumer.md).

---

## 1. O problema em uma frase

Quem consome mensagens que podem chegar repetidas precisa lembrar quais já processou. Se
ele registra "já processei" **antes** de processar e o processamento falha, a mensagem é
descartada como duplicata na próxima entrega, **sem nunca ter sido processada**.

## 2. Por que existe duplicata

A publicação com Outbox é **at-least-once**: o relay pode cair entre a confirmação do
broker e a marcação do bilhete, e reenvia ao voltar
([PROBLEMA_DUAL_WRITE.md](PROBLEMA_DUAL_WRITE.md)). Além disso, o próprio Spring Kafka
reentrega a mensagem quando o consumer lança erro. A mesma mensagem **vai** chegar mais de
uma vez; a questão é só como reconhecê-la.

## 3. Analogia

Um caixa de banco recebe comprovantes para pagar. Para não pagar o mesmo duas vezes, ele
carimba "PAGO" em cada um. Se carimbar **antes** de pagar e o sistema cair no meio, o
comprovante volta carimbado, é recusado como "já pago" e a conta nunca é paga.

## 4. A versão ingênua e o que acontece

```mermaid
sequenceDiagram
    participant K as Kafka
    participant C as Consumer
    participant DB as mensagens_processadas

    K->>C: mensagem X (1ª entrega)
    C->>DB: INSERT X (transação própria, confirma na hora)
    C->>C: processa... falha
    K->>C: mensagem X (retentativa)
    C->>DB: INSERT X
    DB-->>C: chave duplicada
    C->>C: "já vi": descarta
    Note over C,DB: X está registrado como processado,<br/>mas nunca foi processado
```

| Tentativa | Registrou o ID? | Processou? |
|---|---|---|
| 1ª | sim (confirmado) | não (falhou) |
| 2ª | não (já existia) | não (descartou) |

Resultado: **evento perdido**, o mesmo defeito do dual-write, agora do lado de quem consome.
O erro nem aparece no log: a 2ª entrega "dá certo" e esconde a falha da 1ª.

## 5. A solução: registrar e processar juntos

O registro do ID e o processamento entram na **mesma transação**. Se o processamento
falhar, o rollback apaga o registro, e a próxima entrega encontra o caminho livre.

| Tentativa | Registrou o ID? | Processou? |
|---|---|---|
| 1ª | sim, mas desfeito pelo rollback | não (falhou) |
| 2ª | sim | sim |
| Duplicata posterior | não (já existia) | não (descartada corretamente) |

## 6. Armadilhas no caminho

| Armadilha | Por que quebra | Saída |
|---|---|---|
| Capturar o erro de chave duplicada dentro da transação | No PostgreSQL, um comando que falha **aborta a transação inteira**; o commit seguinte falha | `INSERT ... ON CONFLICT DO NOTHING` e checar se inseriu (1) ou não (0) |
| Registrar com `save()` | Com ID preenchido, o `save()` faz merge (UPDATE se existir): a chave nunca recusa nada | INSERT explícito |
| Consumer acessando o repository | Mistura infraestrutura com regra de negócio e dificulta a transação | Consumer só traduz a mensagem; a transação fica no service |

## 7. O que ainda está em aberto

Se o processamento falhar **sempre** (erro permanente, a *poison message*), o Spring Kafka
desiste após 10 tentativas e **pula a mensagem**: o evento se perde, agora de forma visível.
O próximo passo é a **Dead Letter Topic**, um tópico para onde vão as mensagens que esgotaram
as tentativas, para investigar e reprocessar depois.

---

## Relacionados
- [PROBLEMA_DUAL_WRITE.md](PROBLEMA_DUAL_WRITE.md) — por que a entrega é at-least-once
- [../arquitetura/ticket-orders/consumer.md](../arquitetura/ticket-orders/consumer.md) — o consumer real
