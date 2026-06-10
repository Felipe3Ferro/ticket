# Roteiro: Kubernetes e Spring Cloud (etapas 10 e 11)

Continuação do [roteiro de próximas etapas](roteiro-proximas-etapas.md): levar a TicketHigh
do `docker compose` para um cluster Kubernetes **na própria máquina**, sem nuvem e sem
custo, e só então decidir o que o Spring Cloud ainda acrescenta. Não repete as etapas 0 a 9.

## Glossário mínimo

| Termo | Uma linha |
|-------|-----------|
| **Pod** | menor unidade do cluster: um ou mais containers que sempre vivem juntos |
| **Deployment** | mantém N réplicas de um Pod no ar; faz rollout e rollback |
| **StatefulSet** | igual ao Deployment, mas para quem tem disco e identidade fixa (Postgres, Kafka) |
| **Service** | nome DNS estável + balanceamento para os Pods (`http://ticket-catalog:8081`) |
| **Ingress** | porta de entrada HTTP do cluster, roteando por host ou caminho |
| **ConfigMap** / **Secret** | configuração e credenciais fora da imagem |
| **PVC** | pedido de disco persistente que sobrevive ao Pod |
| **Probe** | checagem periódica: `liveness` reinicia o Pod, `readiness` o tira do balanceamento |
| **HPA** | sobe e desce réplicas conforme uma métrica (CPU ou customizada) |
| **kind** | "Kubernetes in Docker": cria um cluster real usando containers como nós |

## Por que dá para estudar de graça

O Kubernetes não exige nuvem: ele exige **nós**. O `kind` transforma containers Docker em
nós, então um cluster de 3 nós é só mais 3 containers na máquina. O que a nuvem adiciona
(LoadBalancer de verdade, disco elástico, control plane gerenciado) não muda nada do que se
aprende em Pod, Service, ConfigMap, probe, rollout ou HPA.

O que **não** se reproduz localmente: custo real, multi-zona, IAM do provedor e tipos de
`LoadBalancer`/`StorageClass` específicos. Nada disso é pré-requisito das etapas abaixo.

### O que instalar

```bash
brew install kind helm k9s stern   # k9s = painel TUI do cluster; stern = logs de vários pods
open -a Docker                     # os nós do kind são containers
```

`kubectl` já existe na máquina. No Docker Desktop, reserve ~8 GB e 4 CPUs para a VM:
o cluster vai rodar 2 Postgres, 1 Redis, 1 Kafka, 2 serviços e o Prometheus.

---

## Etapa 10 — TicketHigh no Kubernetes local

**Objetivo:** subir a plataforma inteira em um cluster `kind`, com configuração fora da
imagem e réplicas de verdade.

```mermaid
flowchart TD
    I[Ingress nginx] --> SC[Service ticket-catalog]
    I --> SO[Service ticket-orders]
    SC --> PC1[Pod catalog] & PC2[Pod catalog]
    SO --> PO1[Pod orders]
    PC1 --> PG1[(StatefulSet ticketdb)]
    PC1 --> RD[(Redis)]
    PO1 --> PG2[(StatefulSet ordersdb)]
    PC1 --> K{{StatefulSet Kafka}}
    K --> PO1
```

### 10.1 Imagem de cada serviço

O Spring Boot gera imagem OCI sem Dockerfile, via buildpacks, e o `kind` carrega a imagem
local no cluster (senão o Pod fica em `ImagePullBackOff` procurando num registro):

```bash
cd ticket-catalog && ./gradlew bootBuildImage --imageName=tickethigh/catalog:0.1
kind load docker-image tickethigh/catalog:0.1 --name tickethigh
```

### 10.2 Do `docker-compose.yml` para os manifests

Escreva os YAML **à mão**, em `k8s/`, um arquivo por peça. Charts prontos escondem
exatamente o que queremos aprender.

| Hoje no compose | No cluster | O que muda de verdade |
|-----------------|------------|-----------------------|
| `postgres` (ticketdb) | StatefulSet + PVC + Service | Flyway roda no start do Pod; `ddl-auto: validate` continua |
| `postgres-orders` | StatefulSet + PVC + Service próprios | *database per service* intacto |
| `redis-catalog` | Deployment + Service | cache pode morrer sem perder dado: não precisa de PVC |
| `kafka` (KRaft) | StatefulSet + Service *headless* | `KAFKA_ADVERTISED_LISTENERS` passa a apontar para o DNS do Pod, não para `localhost` |
| `prometheus` + `grafana` | chart `kube-prometheus-stack` + `ServiceMonitor` | o scrape deixa de ser lista fixa e passa a **descobrir** os Pods |
| serviços rodando no Gradle | Deployment + Service + Ingress | 2 réplicas do catálogo expõem problemas que 1 esconde |
| `environment:` do compose | ConfigMap (config) + Secret (senha) | config sai da imagem: a mesma imagem serve dev e prod |
| `ports: 8081` | Service + regra de Ingress | ninguém fala com o Pod pelo IP |
| `depends_on` | **não existe** | o Pod sobe antes do banco e reinicia até conseguir; quem resolve é `readinessProbe` + retry |

As probes usam o Actuator, que já está no projeto:

| Probe | Caminho | Efeito ao falhar |
|-------|---------|------------------|
| `readinessProbe` | `/actuator/health/readiness` | sai do balanceamento do Service |
| `livenessProbe` | `/actuator/health/liveness` | o Pod é reiniciado |
| `startupProbe` | `/actuator/health` | segura as outras duas durante a subida da JVM |

### 10.3 Escalar expõe a etapa 8

Subir o catálogo para 2 réplicas ativa, sem pedir licença, o item "relay em várias
instâncias" do [hardening](roteiro-proximas-etapas.md#etapa-8--hardening): os dois
`OutboxRelay` varrem a mesma tabela e publicam o mesmo bilhete duas vezes.

```
1 réplica:  relay ──► outbox ──► Kafka            (um publicador)
2 réplicas: relay A ─┐
            relay B ─┴► outbox ──► Kafka          (bilhete publicado 2x)
```

Aqui o consumidor idempotente do capítulo 8 do caderno **salva o sistema**, mas o certo é
o relay competir pela linha (`FOR UPDATE SKIP LOCKED` ou ShedLock). É o melhor momento
para fazer isso: o problema para de ser teórico.

### 10.4 Quebrar de propósito

| Experimento | O que se aprende |
|-------------|------------------|
| `kubectl drain` em um nó | Pods migram; o Service não cai |
| apagar um Pod (`kubectl delete pod`) | o Deployment recria: Pod é descartável |
| `limits.memory` baixo | `OOMKilled`: a JVM precisa de limite coerente com o heap |
| `livenessProbe` apertada | o Pod saudável reinicia em loop (`CrashLoopBackOff`) |
| esquecer o `kind load` | `ImagePullBackOff`: de onde o cluster tira a imagem |
| `kubectl rollout undo` | voltar versão sem downtime |

### 10.5 HPA

`metrics-server` no `kind` precisa de `--kubelet-insecure-tls`. Com ele, um HPA por CPU no
catálogo, validado pelo teste de carga da etapa 6: o k6 sobe a carga, o HPA sobe as réplicas.

**Pronto quando:** `make infra-up` tem um equivalente `kubectl apply -k k8s/`, o fluxo
`POST /eventos` → outbox → Kafka → orders funciona dentro do cluster, o catálogo roda com
2 réplicas sem publicar evento duplicado, e `kubectl delete pod` não derruba o serviço.

---

## Etapa 11 — Spring Cloud: o que ainda faz sentido

**Objetivo:** não instalar peça redundante. Metade do Spring Cloud clássico existe para
resolver o que o Kubernetes já resolve, e juntar os dois sem critério cria duas fontes de
verdade para a mesma coisa.

| Peça do Spring Cloud | No Kubernetes | Veredito para a TicketHigh |
|----------------------|---------------|----------------------------|
| **Eureka** (service discovery) | `Service` + DNS interno | **descartar**: o cluster já resolve nome |
| **Config Server** | ConfigMap / Secret | **descartar**: configuração é objeto do cluster |
| **Spring Cloud LoadBalancer** / Ribbon | kube-proxy | **descartar** |
| **Spring Cloud Gateway** | Ingress / Gateway API | **adotar** na etapa 9: o Ingress roteia, mas não faz JWT, rate limit por usuário nem agregação |
| **Resilience4j** | não tem equivalente | **adotar**: circuit breaker é lógica da aplicação |
| **Micrometer Tracing** + OpenTelemetry | não tem equivalente | **adotar** na etapa 5: o `mensagem-id` precisa de um `traceId` ao lado |
| **spring-cloud-kubernetes** | — | **opcional**: faz `@ConfigurationProperties` ler ConfigMap com *reload* a quente |

Ou seja: nesta arquitetura o Spring Cloud entra pela **resiliência e observabilidade**, não
pelo descobrimento de serviços.

### O desvio didático (e descartável)

Para *entender* por que Eureka e Config Server existiram, vale subir uma vez os dois em um
branch `lab/spring-cloud-classico`, com os serviços rodando fora do cluster, e sentir o
problema que eles resolviam (quem registra, quem consulta, o que acontece quando o registro
cai). Depois **jogue o branch fora** — ele não deve entrar na `main` deste projeto.

**Pronto quando:** existe um capítulo no `docs/caderno/` com a decisão registrada e nenhuma
peça redundante instalada.

---

## Quando quiser sair da máquina, ainda de graça

| Opção | O que dá | Pegadinha |
|-------|----------|-----------|
| **Oracle Cloud Always Free** | 4 vCPU ARM + 24 GB, permanente: roda k3s de verdade com IP público | capacidade da região costuma faltar na criação |
| Crédito inicial de GCP / Azure / AWS | um fim de semana em GKE/EKS gerenciado | control plane do EKS cobra por hora; destrua o cluster |
| `killercoda.com`, labs do KodeKloud | cenários guiados no navegador, inclusive os da prova CKA | ambiente efêmero: nada seu persiste |

---
Relacionados: [`roteiro-proximas-etapas.md`](roteiro-proximas-etapas.md) ·
[`caderno/00-indice.md`](caderno/00-indice.md) ·
[`caderno/07-dual-write-e-outbox`](caderno/07-dual-write-e-outbox/07-dual-write-e-outbox.md)
