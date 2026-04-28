# Por onde começar a ler os docs

Leitura total: cerca de 10 minutos para entender o projeto (itens 1 e 2). O resto é
consulta. Cada informação vive em **um único arquivo** — antes de explicar um conceito,
procure se ele já existe e coloque um link.

| # | Arquivo | Para quê |
|---|---------|----------|
| 1 | [`arquitetura/kafka.md`](arquitetura/kafka.md) | Como o projeto usa Kafka: componentes, fluxo do `POST /eventos` até o consumer, serialização e o que está (ou não) conectado. |
| 2 | [`arquitetura/cache.md`](arquitetura/cache.md) | Como o projeto usa Redis: `@Cacheable`/`@CacheEvict`, TTLs, chaves e invalidação em cascata. |
| 3 | [`kafka-arquitetura-cluster.md`](kafka-arquitetura-cluster.md) | Teoria geral de Kafka (sem relação com o projeto): consulte quando surgir um termo desconhecido. |
| 4 | [`kafka-cheatsheet.md`](kafka-cheatsheet.md) | Comandos prontos para rodar no container (`ticket-kafka-1`). |
| 5 | [`guia-logs-spring-boot.md`](guia-logs-spring-boot.md) | Como ler uma linha de log do Spring Boot, com exemplos do projeto. |
