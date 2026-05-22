# Por onde começar a ler os docs

Leitura total: cerca de 20 minutos para entender a plataforma (itens 1 a 3). O resto é
consulta. Cada informação vive em **um único arquivo** — antes de explicar um conceito,
procure se ele já existe e coloque um link.

A pasta `docs/` é da plataforma inteira. A arquitetura de cada serviço fica em
`arquitetura/{servico}/`.

## Roteiro

| Arquivo | Para quê |
|---------|----------|
| [`roteiro-proximas-etapas.md`](roteiro-proximas-etapas.md) | Próximas etapas do projeto, passo a passo: estoque atômico, pedido, saga, métricas, carga. |

## Arquitetura dos serviços

| # | Arquivo | Para quê |
|---|---------|----------|
| 1 | [`arquitetura/ticket-catalog/outbox.md`](arquitetura/ticket-catalog/outbox.md) | Como o catálogo publica eventos sem dual-write: tabela `outbox_eventos`, `OutboxPublisher` e `OutboxRelay`. |
| 2 | [`arquitetura/ticket-catalog/kafka.md`](arquitetura/ticket-catalog/kafka.md) | Como o catálogo usa Kafka: producer, header `mensagem-id`, serialização única e o que está (ou não) conectado. |
| 3 | [`arquitetura/ticket-orders/consumer.md`](arquitetura/ticket-orders/consumer.md) | Como o orders consome `evento.criado` uma única vez: transação, `ON CONFLICT` e retentativas. |
| 4 | [`arquitetura/ticket-catalog/cache.md`](arquitetura/ticket-catalog/cache.md) | Como o catálogo usa Redis: `@Cacheable`/`@CacheEvict`, TTLs, chaves e invalidação em cascata. |

## Problemas estudados

O problema, o porquê e a ideia da solução, sem depender da tecnologia.

| Arquivo | Problema |
|---------|----------|
| [`problemas/PROBLEMA_DUAL_WRITE.md`](problemas/PROBLEMA_DUAL_WRITE.md) | Gravar em banco e Kafka sem transação em comum: evento perdido e evento fantasma. |
| [`problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md`](problemas/PROBLEMA_IDEMPOTENCIA_NO_CONSUMIDOR.md) | Marcar "já processei" fora da transação: o evento é descartado sem nunca ter sido processado. |
| [`problemas/PROBLEMA_ACOPLAMENTO_ENTRE_SERVICOS.md`](problemas/PROBLEMA_ACOPLAMENTO_ENTRE_SERVICOS.md) | Por que serviços se comunicam por eventos e não chamando uns aos outros. |
| [`problemas/PROBLEMA_LEITURA_SOB_CARGA.md`](problemas/PROBLEMA_LEITURA_SOB_CARGA.md) | Leituras repetidas sob alta carga e o preço do cache. |

## Teoria geral e consulta

| Arquivo | Para quê |
|---------|----------|
| [`kafka-arquitetura-cluster.md`](kafka-arquitetura-cluster.md) | Teoria geral de Kafka (sem relação com o projeto): consulte quando surgir um termo desconhecido. |
| [`kafka-cheatsheet.md`](kafka-cheatsheet.md) | Comandos prontos para rodar no container (`ticket-kafka-1`). |
| [`guia-logs-spring-boot.md`](guia-logs-spring-boot.md) | Como ler uma linha de log do Spring Boot, com exemplos do projeto. |
| [`guia-laboratorio-consumer.md`](guia-laboratorio-consumer.md) | Roteiro prático: subir tudo, provocar duplicata e falha (`SIMULAR_FALHA`) e observar retentativas e DLT. |
