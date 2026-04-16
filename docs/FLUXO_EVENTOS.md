# 🎯 Fluxo de Criação e Listagem de Eventos — TicketHigh Catalog

## 📋 Índice

1. [Visão Geral](#visão-geral)
2. [Fluxo de Criação](#fluxo-de-criação-de-evento)
3. [Fluxo de Listagem](#fluxo-de-listagem-de-eventos)

---

## Visão Geral

Este documento descreve o fluxo completo de **criação** e **listagem** de eventos no microsserviço de catálogo da TicketHigh.

A arquitetura segue o padrão **Controller → Service → Repository** com validação, cache e persistência em banco de dados.

**Fluxo de Requisição:**

1. **HTTP Request** → Cliente envia JSON
2. **Controller** → Valida DTO com `@Valid`
3. **Service** → Lógica de negócio, cache e transações
4. **Repository** → Acesso ao banco (Spring Data JPA)
5. **PostgreSQL** → Persistência dos dados
6. **Redis Cache** → Armazena resultados frequentes
7. **Mapper** → Converte DTO ↔ Entity (MapStruct)
8. **HTTP Response** → JSON retornado ao cliente

---

## Fluxo de Criação de Evento

**Request HTTP:**

```http
POST /api/v1/eventos
Content-Type: application/json

{
  "nome": "Rock in Rio 2026",
  "descricao": "Festival de música internacional",
  "dataHora": "2026-10-15T20:00:00",
  "local": "Cidade do Rock - Rio de Janeiro"
}
```

### Passo 1️⃣ — Validação no Controller

Controller recebe e valida

**Arquivo:** `EventoController.java` (linhas 26-36)

```java
@PostMapping
public ResponseEntity<EventoResponseDTO> criarEvento(
    @Valid @RequestBody EventoRequestDTO eventoRequestDTO) {
  EventoResponseDTO eventoCriado = eventoService.criarEvento(eventoRequestDTO);
  URI location = ServletUriComponentsBuilder.fromCurrentRequest()
      .path("/{id}")
      .buildAndExpand(eventoCriado.id())
      .toUri();
  return ResponseEntity.created(location).body(eventoCriado);
}
```

**O que acontece:**

- `@Valid` ativa a validação automática do DTO usando `jakarta.validation.constraints`
  - Valida: `@NotBlank`, `@NotNull`, padrões de dados, etc.
- Se falhar → retorna **400 Bad Request** com `ErroResponse`
- Se passar → segue para o Service

---

### Passo 2️⃣ — Persistência no Service

Service mapeia e persiste

**Arquivo:** `EventoService.java` (linhas 26-33)

```java
@Transactional
@CacheEvict(value = CacheConstants.CACHE_EVENTOS, allEntries = true)
public EventoResponseDTO criarEvento(EventoRequestDTO eventoRequestDTO) {
  Evento evento = eventoMapper.toEntity(eventoRequestDTO);  // ← MapStruct
  evento.definirTiposIngresso(evento.getTiposIngresso());
  Evento eventoSalvo = eventoRepository.save(evento);
  return eventoMapper.toResponseDTO(eventoSalvo);
}
```

**Detalhes das Anotações:**

| Anotação | O que faz | Quando executa |
| --- | --- | --- |
| `@Transactional` | Abre transação no PostgreSQL. Se erro → rollback automático | Antes do método |
| `@CacheEvict` | **Após o método terminar com sucesso**, limpa TODO o cache Redis | Depois do método |

⚠️ **Ponto importante:** `@CacheEvict` só executa **DEPOIS** que o método termina! Se houver exceção, o cache NÃO é limpo.

**Fluxo de Execução Detalhado:**

```txt
1. Spring intercepta a chamada do método
2. @Transactional abre transação no BD
3. eventoMapper.toEntity() — MapStruct converte DTO → Entity
4. evento.definirTiposIngresso() — Seta tipos (inicialmente vazio)
5. eventoRepository.save(evento) — Insere no PostgreSQL
   └─ INSERT INTO evento (id, nome, descricao, data_hora, local) VALUES (...)
   └─ UUID gerado automaticamente
   └─ Transação ainda aberta (não fez commit)
6. eventoMapper.toResponseDTO() — Converte Entity → ResponseDTO
7. MÉTODO TERMINA COM SUCESSO ✓
   ↓
8. @Transactional faz COMMIT (efetiva a inserção no BD)
   ↓
9. @CacheEvict executa (APÓS sucesso) — limpa Redis
   └─ Chave CACHE_EVENTOS deletada
   ↓
10. Método retorna EventoResponseDTO
```

---

### Passo 3️⃣ — Response ao Cliente

Response HTTP 201 Created

```http
HTTP/1.1 201 Created
Location: /api/v1/eventos/550e8400-e29b-41d4-a716-446655440000
Content-Type: application/json

{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "nome": "Rock in Rio 2026",
  "descricao": "Festival de música internacional",
  "dataHora": "2026-10-15T20:00:00",
  "local": "Cidade do Rock - Rio de Janeiro"
}
```

**Header `Location`:** Cliente pode acessar o recurso criado via `GET /api/v1/eventos/{id}`

---

## Fluxo de Listagem de Eventos

### 🔄 Fluxo Detalhado

**Request HTTP:**

```http
GET /api/v1/eventos
```

### Passo 1️⃣ — Requisição no Controller

Controller chama Service

**Arquivo:** `EventoController.java` (linhas 38-43)

```java
@GetMapping
public ResponseEntity<List<EventoResponseDTO>> listarEventos() {
  List<EventoResponseDTO> eventos = eventoService.listarEventos();
  return ResponseEntity.ok(eventos);
}
```

---

### Passo 2️⃣ — Busca com Cache no Service

Service consulta com Cache

**Arquivo:** `EventoService.java` (linhas 35-41)

```java
@Transactional(readOnly = true)
@Cacheable(value = CacheConstants.CACHE_EVENTOS)
public List<EventoResponseDTO> listarEventos() {
  return eventoRepository.findAllWithTiposIngresso().stream()
      .map(eventoMapper::toResponseDTO)
      .toList();
}
```

**Detalhes:**

| Anotação | O que faz |
| --- | --- |
| `@Transactional(readOnly = true)` | Abre transação somente-leitura (otimização) |
| `@Cacheable` | Se resultado estiver em Redis → retorna. Senão → executa e armazena |

### 🎯 Fluxo de Cache (Redis)

**1ª chamada (sem cache):**

```txt
GET /api/v1/eventos
    ↓
Spring verifica Redis: MISS
    ↓
Executa query no PostgreSQL
    ↓
Armazena resultado em Redis
    ↓
Retorna JSON (~50ms)
```

**2ª-N chamadas (com cache):**

```txt
GET /api/v1/eventos
    ↓
Spring verifica Redis: HIT ✓
    ↓
Retorna direto da memória (~5ms) ⚡
```

**Após criar evento:**

```txt
POST /api/v1/eventos
    ↓
Salva no PostgreSQL
    ↓
@CacheEvict limpa Redis
    ↓
Próxima listagem busca BD novamente (dados frescos)
```

**Query JPQL (no Repository):**

**Arquivo:** `EventoRepository.java` (linhas 13-14)

```java
@Query("SELECT DISTINCT e FROM Evento e LEFT JOIN FETCH e.tiposIngresso")
List<Evento> findAllWithTiposIngresso();
```

**Query SQL compilada pelo Hibernate:**

```sql
SELECT DISTINCT e1_0.id, e1_0.data_hora, e1_0.descricao, e1_0.local, e1_0.nome,
       ti1_0.evento_id, ti1_0.id, ti1_0.nome_setor, ti1_0.preco, ti1_0.quantidade_disponivel
FROM evento e1_0
LEFT JOIN tipo_ingresso ti1_0 ON e1_0.id = ti1_0.evento_id
```

**Por quê `LEFT JOIN FETCH`?** Evita problema N+1:

- ❌ Sem fetch join: 1 query eventos + N queries tipos → N+1 queries (lento)
- ✅ Com fetch join: 1 query (mais cara, mas carrega tudo de uma vez)

---

### Passo 3️⃣ — Conversão DTO

Conversão e Response

```java
.map(eventoMapper::toResponseDTO)  // Evento → EventoResponseDTO
.toList()                          // Coleção tipada
```

---

### Passo 4️⃣ — Response ao Cliente

Response HTTP 200 OK

```http
HTTP/1.1 200 OK
Content-Type: application/json

[
  {
    "id": "550e8400-e29b-41d4-a716-446655440000",
    "nome": "Rock in Rio 2026",
    "descricao": "Festival de música internacional",
    "dataHora": "2026-10-15T20:00:00",
    "local": "Cidade do Rock - Rio de Janeiro"
  },
  {
    "id": "660e8400-e29b-41d4-a716-446655440001",
    "nome": "Lollapalooza 2026",
    "descricao": "Festival indie e eletrônico",
    "dataHora": "2026-03-27T14:00:00",
    "local": "Autódromo José Paulo Campos - São Paulo"
  }
]
```
