# CLAUDE.md — TicketHigh: Plataforma

Regras comuns a **todos** os microsserviços deste repositório. O contexto de cada serviço
(negócio, pacotes, portas, banco) fica no `CLAUDE.md` da pasta dele:

- [`ticket-catalog/CLAUDE.md`](ticket-catalog/CLAUDE.md) — catálogo de eventos e tipos de ingresso
- [`ticket-orders/CLAUDE.md`](ticket-orders/CLAUDE.md) — pedidos (v1: consome eventos do catálogo)

---

## 1. Plataforma e Serviços

A **TicketHigh** é uma plataforma de venda de ingressos projetada para suportar altíssima
concorrência. Toda decisão de código deve priorizar consistência arquitetural, performance
sob carga e rastreabilidade de eventos.

| Serviço          | Pasta             | Porta | Banco (porta)        | Papel no Kafka         |
|------------------|-------------------|-------|----------------------|------------------------|
| `ticket-catalog` | `ticket-catalog/` | 8081  | `ticketdb` (5432)    | Produtor (via Outbox)  |
| `ticket-orders`  | `ticket-orders/`  | 8082  | `ordersdb` (5433)    | Consumidor idempotente |

### Regras entre serviços
- **Cada serviço é um projeto independente**: seu próprio `gradlew`, `build.gradle` e deploy.
  Nada de build compartilhado
- **Cada serviço é dono do seu banco** (database per service). Um serviço **nunca** lê ou
  escreve no banco de outro
- **Serviços não compartilham código.** O contrato entre eles (nome do tópico, header
  `mensagem-id`, formato JSON do payload) é **duplicado como constante** em cada serviço
  (`KafkaTopics`, `MensagemHeaders`). Mudar o contrato exige mudar os dois lados
- Comunicação entre serviços: **somente via Kafka** (assíncrona)
- A infraestrutura compartilhada sobe pelo `docker-compose.yml` da raiz (`make infra-up`)

---

## 2. Stack Tecnológica

| Tecnologia                      | Versão / Detalhe                                               |
|---------------------------------|----------------------------------------------------------------|
| Java                            | 21 — use records, sealed classes e pattern matching            |
| Spring Boot                     | 4.0.3 — atenção às novas especificações de autoconfiguração    |
| Banco de Dados                  | PostgreSQL (um por serviço)                                    |
| Cache                           | Redis (`@Cacheable`, `@CacheEvict`) — nos serviços que precisam |
| Mensageria                      | Apache Kafka (`KafkaTemplate`, Outbox Pattern)                 |
| Observabilidade                 | Micrometer + Prometheus + Grafana + Spring Actuator            |
| Migrations                      | Flyway (`src/main/resources/db/migration` de cada serviço)     |
| Mapeamento                      | MapStruct + Lombok                                             |
| Build                           | Gradle (um wrapper por serviço)                                |

---

## 3. Estrutura de Pacotes (Canônica)
```
br.ferro.ticket.{servico}
├── app/
│   ├── controller/       # REST Controllers (@RestController)
│   ├── dto/              # Records: XxxRequestDTO, XxxResponseDTO
│   ├── exception/        # GlobalExceptionHandler + ErroResponse record
│   ├── mapper/           # Interfaces MapStruct (XxxMapper)
│   └── service/          # Application Services (XxxService)
├── domain/
│   ├── entity/           # Entidades JPA puras (sem lógica de infraestrutura)
│   └── repository/       # Interfaces Spring Data JPA
└── infra/
    ├── messaging/        # Producers, Consumers, Outbox
    └── config/           # Beans de configuração (Redis, Kafka, Micrometer, etc.)
```

---

## 4. Regras Inegociáveis

### 4.1 Blindagem de API
- **NUNCA** retorne ou receba Entidades JPA nos Controllers
- Use `record` para todos os DTOs: `XxxRequestDTO`, `XxxResponseDTO`
- Todo mapeamento passa pelo MapStruct — proibido mapeamento manual em service/controller

### 4.2 Validação e Tratamento de Erros
- Todas as entradas no Controller devem usar `jakarta.validation.constraints`
- Erros de validação são tratados **exclusivamente** no `GlobalExceptionHandler`
- O retorno de erro deve sempre usar o record `ErroResponse`:
```java
record ErroResponse(LocalDateTime timestamp, Integer status, String message, List<String> errors) {}
```

### 4.3 Cache com Redis
- Leituras pesadas ou frequentes: `@Cacheable(value = "xxx", key = "#id")`
- Após toda mutação (create/update/delete): `@CacheEvict` no método do service
- Nomes de cache devem ser constantes definidas em `CacheConstants`

### 4.4 Mensageria — Event-Driven
- Criar ou alterar recursos-chave **obrigatoriamente** publica no Kafka
- **Publicação via Outbox Pattern**: o service grava o bilhete na tabela `outbox_eventos`
  **na mesma transação** do dado de negócio; o relay (`@Scheduled`) publica e só marca
  `enviado_em` após a confirmação do broker. Nunca chame o Kafka direto do service
  (ver `docs/caderno/07-dual-write-e-outbox/07-dual-write-e-outbox.md`)
- Tópicos devem ser constantes definidas em `KafkaTopics` — nunca strings literais
- Payload das mensagens: DTOs serializados como JSON — **nunca** entidades JPA
- O payload é serializado **uma única vez** (no registro da outbox, com `tools.jackson`) e
  enviado como texto com `StringSerializer`. Para serializar objetos direto no Kafka, use
  `JacksonJsonSerializer` (`JsonSerializer` está deprecated desde Kafka 4.0)
- O ID do bilhete viaja no header `mensagem-id` (`MensagemHeaders.ID_MENSAGEM`)
- **Todo consumer é idempotente**: a entrega é at-least-once, então a mesma mensagem pode
  chegar mais de uma vez

### 4.5 Banco de Dados
- `ddl-auto: validate` — o Hibernate **não altera** o esquema, apenas valida
- Toda alteração estrutural: script SQL em `db/migration/V{n}__{descricao}.sql`
- Convenção de nomenclatura SQL: `snake_case` para tabelas e colunas

### 4.6 Observabilidade
- Todos os endpoints expostos via Spring Actuator
- Prometheus configurado para scrape das métricas em `/actuator/prometheus`
- Métricas customizadas de negócio via `MeterRegistry` do Micrometer
- Dashboards de visualização no Grafana

---

## 5. Convenções de Nomenclatura

| Artefato              | Padrão                                | Exemplo                              |
|-----------------------|---------------------------------------|--------------------------------------|
| Controller            | `{Recurso}Controller`                 | `EventoController`                   |
| Service               | `{Recurso}Service`                    | `EventoService`                      |
| Mapper (MapStruct)    | `{Recurso}Mapper`                     | `EventoMapper`                       |
| Request DTO           | `{Acao}{Recurso}RequestDTO`           | `CreateEventoRequestDTO`             |
| Response DTO          | `{Recurso}ResponseDTO`                | `EventoResponseDTO`                  |
| Entidade JPA          | `{Recurso}` (sem sufixo)              | `Evento`                             |
| Migration Flyway      | `V{n}__{acao_recurso}.sql`            | `V3__add_capacity_to_evento.sql`     |
| Tópico Kafka          | `tickethigh.{servico}.{recurso}.{acao}` | `tickethigh.catalog.evento.criado` |
| Constantes de Cache   | `UPPER_SNAKE_CASE` em `CacheConstants`| `CACHE_EVENTOS`                      |
| Tabelas SQL           | `snake_case` no plural                | `eventos`, `lotes_ingresso`          |

---

## 6. Fluxo Padrão de uma Feature
```
Request HTTP
    → Controller (valida DTO com jakarta.validation)
    → Service (lógica de negócio, cache)
    → Repository (persistência via Spring Data JPA)
    → OutboxPublisher (bilhete na outbox, mesma transação)
    → Mapper (Entity → ResponseDTO via MapStruct)
    → Response HTTP

Em segundo plano:
    OutboxRelay (@Scheduled) → Kafka → marca enviado_em após confirmação
    Consumer do outro serviço → descarta duplicatas pelo header mensagem-id
```

> O service **não fala com o Kafka**: ele só grava o bilhete. Quem publica é o relay,
> fora da requisição, por isso a resposta HTTP nunca espera o broker.

---

## 7. Estratégia de Testes (⚠️ ATENÇÃO ESPECIAL SPRING BOOT 4)

### 7.1 Testes de Controller — `@WebMvcTest`
```java
// ✅ Import correto no Spring Boot 4
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;

// ✅ Obrigatório: MockitoBean (Spring Boot 4)
import org.springframework.test.context.bean.override.mockito.MockitoBean;

// ✅ Obrigatório: Jackson 3
import tools.jackson.databind.ObjectMapper;
```

**Proibições absolutas em testes de controller:**
- ❌ `import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest` — pacote do Spring Boot 3
- ❌ `@MockBean` — deprecated, substituído por `@MockitoBean`
- ❌ `import com.fasterxml.jackson` — Jackson 2, substituído por `tools.jackson`

**Padrão obrigatório de nomenclatura de testes:**
```java
@Test
@DisplayName("Deve [comportamento esperado] quando [condição]")
void nomeDoMetodo_shouldReturnX_whenY() { ... }
```

**Estrutura obrigatória — Arrange / Act / Assert:**
```java
// Arrange — prepara dados e mocks
// Act — executa a ação
// Assert — verifica o resultado
```

**Cobertura mínima obrigatória por endpoint:**
- ✅ Cenário feliz (200/201)
- ✅ Validação inválida (400) — validar campos do `ErroResponse`
- ✅ Recurso não encontrado (404)

### 7.2 Testes de Service — Unitários Puros
```java
@ExtendWith(MockitoExtension.class) // sem Spring
class EventoServiceTest {
    @Mock private EventoRepository eventoRepository;
    @Mock private EventoMapper eventoMapper;
    @Mock private OutboxPublisher outboxPublisher;
    @InjectMocks private EventoService eventoService;
}
```

- Zero Spring context — apenas Mockito puro
- Verificar obrigatoriamente: `verify(repository).save(...)` e
  `verify(outboxPublisher).registrar(...)`

### 7.3 Pirâmide de Testes
```
        /\
       /E2E\               ← @SpringBootTest (poucos)
      /------\
     /Integração\          ← @WebMvcTest, @DataJpaTest (médio volume)
    /------------\
   /  Unitários   \        ← JUnit + Mockito puro (maioria)
  /----------------\
```

---

## 8. Anti-Patterns Banidos

| Anti-Pattern                          | Motivo                                              | Alternativa                        |
|---------------------------------------|-----------------------------------------------------|------------------------------------|
| `@Autowired` em campos                | Dificulta testes e viola imutabilidade              | Injeção por construtor             |
| Lógica de negócio no Controller       | Viola separação de responsabilidades                | Mover para o Service               |
| `@JsonIgnore` em entidade JPA         | Expõe entidade na camada HTTP                       | Usar DTOs com MapStruct            |
| `JsonSerializer` (Kafka)              | Deprecated desde Spring Kafka 4.0                   | Usar `JacksonJsonSerializer`       |
| `@MockBean` em testes                 | Deprecated no Spring Boot 4                         | Usar `@MockitoBean`                |
| `com.fasterxml.jackson` em testes     | Jackson 2, incompatível com Spring Boot 4           | Usar `tools.jackson.databind`      |
| Strings literais para tópicos/caches  | Magic strings espalhadas, difícil manutenção        | Usar `KafkaTopics` e `CacheConstants` |
| `Optional.get()` sem verificação      | Causa `NoSuchElementException` em runtime           | Usar `orElseThrow` com exceção de domínio |
| `System.out.println`                  | Sem rastreabilidade em produção                     | Usar `@Slf4j` com `log.info/warn/error` |
| Queries N+1                           | Destrói performance em alta concorrência            | Usar fetch joins ou `@EntityGraph` |
| Chamar o Kafka dentro do service      | Dual-write: perde ou inventa eventos                | Gravar na outbox (`OutboxPublisher`) |
| Código compartilhado entre serviços   | Acopla deploys e versões                            | Duplicar o contrato como constante |
| `spring-kafka` sem starter (Boot 4)   | Sem autoconfiguração: `@KafkaListener` ignorado em silêncio | `spring-boot-starter-kafka` |
| Marcar "já processei" fora da transação do processamento | Falha no processamento vira duplicata descartada: evento perdido | Registro do ID + processamento no mesmo `@Transactional` |

---

## 9. Padronização de Git — Conventional Commits com Gitmoji

### Formato obrigatório
```
<gitmoji> <tipo>(<escopo>): <título em português no imperativo>

<corpo explicando o PORQUÊ da mudança — obrigatório para feat e fix>
```

O escopo pode ser o serviço (`catalog`, `orders`) ou o assunto (`kafka`, `outbox`).

### Tipos e Gitmojis

| Tipo       | Gitmoji | Quando usar                                      |
|------------|---------|--------------------------------------------------|
| `feat`     | ✨       | Nova funcionalidade                              |
| `fix`      | 🐛       | Correção de bug                                  |
| `refactor` | ♻️       | Refatoração sem mudança de comportamento         |
| `test`     | ✅       | Adição ou correção de testes                     |
| `docs`     | 📝       | Documentação                                     |
| `chore`    | 🔧       | Configuração, build, dependências                |
| `perf`     | ⚡       | Melhoria de performance                          |

### Exemplos corretos
```
✨ feat(evento): adicionar endpoint de criação de evento

Implementa o POST /api/v1/eventos com validação via jakarta.validation,
publicação no Kafka via whenComplete e cache Redis invalidado via @CacheEvict.
O endpoint segue o fluxo padrão definido no CLAUDE.md.
```
```
🐛 fix(kafka): corrigir serialização do payload do evento

O JsonSerializer estava deprecated desde Kafka 4.0 causando warnings no build.
Substituído por JacksonJsonSerializer compatível com Jackson 3.
```
```
✅ test(evento): adicionar testes do controller com cenários de erro

Cobre cenário feliz (201), validação inválida (400) e não encontrado (404).
Usa @MockitoBean e tools.jackson conforme exigido pelo Spring Boot 4.
```

---

## 10. Padronização de Documentação (`docs/`)

A pasta `docs/` fica na **raiz** e é da plataforma inteira. A arquitetura de cada serviço —
problema e solução real juntos — fica no [`docs/caderno/`](docs/caderno/00-indice.md),
um capítulo por assunto.

### Público e estilo
- Escreva para **quem tem base técnica, mas não conhece aquele assunto** — não explique o
  básico de programação, mas defina todo termo específico na primeira vez que aparecer
- Texto **sucinto, técnico e direto**: frases curtas, sem introdução longa, sem repetir
  o que o título já diz
- Prefira tabela, lista e diagrama mermaid a parágrafos longos; use analogia só se ela
  encurtar a explicação

### Tamanho: leitura de 5 a 10 minutos
- Cada arquivo deve ser lido em **5 a 10 minutos** (referência: ~150 a 250 linhas, contando
  diagramas)
- Um arquivo = **um assunto**. Se o arquivo passar disso ou começar a tratar um segundo
  assunto, **pare e divida em outro arquivo** de 5 a 10 minutos, ligando os dois por link
- Antes de aumentar um arquivo, pergunte: "isto cabe no mesmo assunto e no mesmo tempo de
  leitura?" Se não, crie um novo

### Sem duplicação
- Cada informação vive em **um único arquivo**; nos demais, use link
- Antes de escrever um conceito, procure se ele já existe em `docs/`
- Separe **teoria geral** (vale para qualquer projeto) de **arquitetura do projeto** e de
  **comandos** (cheatsheets)
- **Problema + solução real**: cada problema de arquitetura vira um capítulo do
  [`docs/caderno/`](docs/caderno/00-indice.md), cobrindo junto o porquê (problema, analogia,
  custo) e o como (diagramas, tabelas, código real, teste). Não existe uma pasta
  `docs/arquitetura/` nem `docs/problemas/` separada — isso duplicaria o que o caderno já
  conta

### Estrutura mínima de um arquivo
1. Título + 1 ou 2 frases dizendo o que o arquivo cobre (e o que está em outro arquivo)
2. Seções curtas, cada uma com um diagrama ou tabela quando houver mecanismo a mostrar
3. Rodapé com links para os arquivos relacionados

### `docs/caderno/` — um capítulo por problema, com diagrama e código real
- Cada capítulo é uma **pasta** `NN-assunto/` com dois arquivos: o texto `NN-assunto.md` e a
  versão visual `visual.html` (cartões com pouco texto e uma bolinha percorrendo o fluxo). O
  `visual.html` só declara `window.PAGINA` (cartões, caixas e passos); o motor é um só, em
  `docs/caderno/_visual/` (`visual.css` e `visual.js`, que documenta o formato no topo)
- Cada capítulo junta, nesta ordem: o problema (porquê, analogia curta), a ideia da solução,
  o diagrama de como funciona, o código real e a prova (teste, ou lacuna se não existir)
- Escolha o diagrama pelo que quer mostrar:
  - `flowchart` — componentes e onde vivem no código
  - `sequenceDiagram` — ordem dos passos de um fluxo (ex: `POST /eventos` até o consumer)
  - `flowchart` com ramificação — decisões (hit/miss, invalidação em cascata)
- Dados que não são fluxo (configuração, mapa método → anotação, status do que está
  conectado) vão em **tabela curta**, nunca em parágrafo
- Descreva o **estado real do código**, com nomes reais de classes, tópicos e caches; nada
  hipotético nem teoria geral de outra tecnologia — termos novos ganham glossário de 1 linha
- Sem trechos longos de código: cite o nome da classe/anotação e só o trecho que prova o
  ponto, igual aos capítulos existentes
- Ao mudar o código descrito, atualize o capítulo **e o `visual.html`** na mesma alteração

### Manutenção
- Todo arquivo novo ou removido deve ser refletido em `docs/00-LEIA-PRIMEIRO.md`
- Ao mudar o código descrito, atualize o doc na mesma alteração; não deixe link quebrado
- Não registre histórico de correções nem "o que mudou nesta sessão" — o git já faz isso
