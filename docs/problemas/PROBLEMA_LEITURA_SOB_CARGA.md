# Problema: Leitura repetida sob alta carga (e o preço de resolvê-la)

Estado: **parcialmente resolvido** (2026-10-20). Detalhes de implementação em
[../arquitetura/ticket-catalog/cache.md](../arquitetura/ticket-catalog/cache.md).

---

## 1. O problema em uma frase

Em uma venda de ingressos, milhares de pessoas pedem **a mesma informação** (a lista de
eventos, os setores de um show) ao mesmo tempo. Se cada pedido vai ao banco, o banco vira o
gargalo, mesmo que a resposta seja idêntica todas as vezes.

## 2. Analogia

Um balcão de informações onde cem pessoas perguntam "que horas começa o show?". O atendente
pode abrir a agenda cem vezes, ou escrever a resposta num quadro e apontar para ele.

## 3. Por que isso importa aqui

O catálogo é **muito mais lido do que escrito**. Leituras repetidas e idênticas desperdiçam
o recurso mais caro da arquitetura: o banco de dados.

## 4. A solução: guardar a resposta pronta em memória

Perguntar ao banco só na primeira vez e guardar a resposta numa memória rápida. As
próximas perguntas iguais são respondidas dali, sem tocar no banco.

Ganhos:
- O banco recebe uma fração das consultas.
- A resposta fica mais rápida, porque vem da memória.
- Em picos de tráfego, o sistema degrada com mais calma.

## 5. O preço: o dado pode ficar velho

Guardar a resposta cria um problema novo: se o dado mudar no banco, a cópia guardada fica
**desatualizada**. Por isso toda escrita precisa limpar o que ficou velho.

No `TipoIngressoService.remover`, por exemplo, quatro visões do mesmo dado precisam ser
limpas (o item, a lista do evento, o evento com sua sub-lista e a lista geral). Esquecer
uma delas serve dado antigo até a cópia expirar sozinha.

Por isso toda cópia tem um **prazo de validade (TTL)**: mesmo que alguém esqueça de
limpar, o erro dura no máximo alguns minutos.

## 6. Um problema parente: consultas N+1

Mesmo sem cópia em memória, uma leitura pode ser lenta por **perguntar demais ao banco**:
buscar uma lista de eventos e fazer uma consulta extra por evento para trazer seus setores.
A solução é pedir tudo junto numa consulta só (`findByIdWithTiposIngresso` usa fetch join).

## 7. O que ainda está em aberto

| Risco | Descrição | Estado |
|---|---|---|
| **Limpeza antes do commit** | A cópia é limpa antes de a transação confirmar. Se houver rollback, o cache fica limpo mas o banco com o dado antigo. | Não tratado |
| **Cache stampede** | Quando uma cópia expira, milhares de requisições simultâneas podem ir ao banco ao mesmo tempo. | Não tratado |
| **Sem métricas** | Não medimos quantas respostas saem da memória e quantas vão ao banco. | Não tratado |

> Ligação com o estoque: a quantidade disponível muda a cada compra. Guardá-la em cache
> como as outras informações serve dado velho. Esse ponto será estudado junto com o
> controle de concorrência.
