# Problema: Acoplamento entre serviços

Estado: **solução parcial** (2026-10-20). Detalhes de implementação em
[../arquitetura/ticket-catalog/kafka.md](../arquitetura/ticket-catalog/kafka.md).

---

## 1. O problema em uma frase

Quando algo importante acontece no catálogo (um evento é criado), outros serviços
precisam saber. Se o catálogo chamar cada um deles diretamente, ele passa a depender de
todos.

## 2. Analogia

Um gerente que, a cada novidade, liga para o financeiro, o marketing e o estoque. Se um
deles não atende, o gerente trava. Se surge um departamento novo, é preciso mudar o
gerente. A alternativa é um **mural de avisos**: o gerente afixa "evento X criado" e cada
departamento lê quando puder.

## 3. O que o acoplamento direto causa

| Problema | Consequência |
|---|---|
| **Dependência de disponibilidade** | Se o serviço chamado está fora do ar, a criação do evento falha junto. |
| **Lentidão somada** | A resposta ao usuário espera cada chamada terminar. |
| **Conhecimento demais** | O catálogo precisa saber quem são os interessados. Um novo interessado exige mudar o catálogo. |

## 4. A solução: publicar o fato e seguir em frente

O catálogo apenas **registra o fato** ("evento criado") num canal intermediário e
responde ao usuário. Quem tem interesse lê o fato por conta própria, no seu ritmo.

- O catálogo não sabe quem lê, nem quantos leem.
- Se um leitor está fora do ar, a mensagem espera por ele.
- Novos interessados entram sem alterar o catálogo.

No `ticket-catalog`, `POST /eventos` responde `201` sem esperar o consumer: o envio é
assíncrono.

## 5. O preço que isso cobra

| Custo | Explicação |
|---|---|
| **Consistência eventual** | Quem lê pode ver o fato alguns instantes depois, e não na hora. |
| **Mensagens podem duplicar** | Para não perder, o sistema aceita entregar mais de uma vez. Quem lê precisa ser **idempotente**. |
| **Consistência com o banco** | Gravar no banco e publicar o fato são duas gravações: ver [PROBLEMA_DUAL_WRITE.md](PROBLEMA_DUAL_WRITE.md). |
| **Falhas silenciosas** | Se quem lê falha, ninguém é avisado, a menos que exista um tratamento de erro. |

## 6. O que ainda está em aberto

| Item | Estado |
|---|---|
| Só `criarEvento` publica; remoção e tipos de ingresso não publicam | Não tratado |
| Consumer no `ticket-orders` (idempotente) | Resolvido (ver [PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md](PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md)) |
| Tratamento de mensagens que falham (dead-letter) | Não configurado |
| Consistência banco ↔ publicação | Resolvido (Outbox) |
