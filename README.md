# ms-feature-flags-management

Microserviço responsável pelo ciclo de vida de feature flags dentro da plataforma **Switchboard**. Parte da [arquitetura de microsserviços](https://github.com/CassioCintra/platform-ops/blob/main/ARCHITECTURE.md).

## Stack

| Componente   | Tecnologia                  |
|--------------|-----------------------------|
| Runtime      | Java 25                     |
| Framework    | Spring Boot 4.0.6           |
| Banco        | PostgreSQL 16               |
| Event Bus    | Kafka 4.0 (KRaft)           |

=======
| Auth         | ms-auth (Spring Authorization Server) |
| Migrations   | Flyway                      |
| Testes       | JUnit 5 + Testcontainers    |

## Rodando localmente

### Pré-requisitos

- Java 25
- Docker

### 1. Subir a infraestrutura

```bash
# No repositório platform-ops
docker compose up -d
```

Sobe PostgreSQL (5432), Kafka (9092) e ms-auth (9000).

### 2. Rodar a aplicação

```bash
./mvnw spring-boot:run
```

A API ficará disponível em:

```
http://localhost:8081/feature-flag/v1
```

Swagger UI disponível em:
- **Direto:** `http://localhost:8081/feature-flag/v1/swagger-ui.html`
- **Via gateway:** `http://localhost:8090/swagger-ui.html` (seletor com todos os serviços)

## API

### Base URL

```
http://localhost:8081/feature-flag/v1
```

Todas as rotas exigem JWT válido no header `Authorization: Bearer <token>`, com a claim `workspace_id`. Criar, alterar e remover flags exige também a claim `role` com `EDITOR` ou `ADMIN`; `VIEWER` e aplicações só leem e avaliam.

### Endpoints

| Método   | Rota                        | Descrição                                      |
|----------|-----------------------------|------------------------------------------------|
| `POST`   | `/flags`                    | Cria uma flag                                  |
| `GET`    | `/flags`                    | Lista flags com filtros                        |
| `PATCH`  | `/flags/{key}`              | Atualiza campos, a chave geral ou a lista inteira de ambientes |
| `PUT`    | `/flags/{key}/environments/{env}` | Liga ou desliga a flag em um ambiente, sem mexer nos outros |
| `DELETE` | `/flags/{key}`              | Remove uma flag                                |
| `GET`    | `/flags/{key}/evaluate`     | Avalia uma flag para um contexto               |
| `POST`   | `/flags/evaluate-batch`     | Avalia múltiplas flags (usado pelo SDK)        |
| `GET`    | `/services`                 | Lista serviços registrados e suas flags        |
| `PUT`    | `/internal/workspaces/{id}/read-access` | Garante a leitura das flags no Consul. Só para o `ms-workspace-management` (escopo `applications:manage`); o gateway recusa |

### Exemplos

**Criar flag**

```http
POST /feature-flag/v1/flags
Content-Type: application/json

{
  "flagName": "checkout_v2",
  "serviceName": "checkout-api",
  "type": "ROLLOUT",
  "rollout": 30,
  "environments": {
    "dev": true,
    "staging": false,
    "prod": false
  },
  "tags": ["payments", "checkout"],
  "owner": "payments-team",
  "expiresAt": "2099-09-01"
}
```

> `expiresAt` é só um lembrete de quando remover a flag do código e não pode ser uma data que já passou: a resposta é 400.

> Todos os ambientes nascem desativados (`false`) independente do payload enviado. A ativação é feita por ambiente, com `PUT /flags/{key}/environments/{env}`.

**Ativar em um ambiente**

```http
PUT /feature-flag/v1/flags/checkout_v2/environments/dev
Content-Type: application/json

{
  "enabled": true
}
```

Os outros ambientes continuam como estão para as aplicações. Se a chave geral (`enabled`) estiver desligada, ela liga junto, e só o ambiente pedido fica ativo. Um ambiente desconhecido responde 404.

Para desligar a flag em todos os ambientes de uma vez, envie `{"enabled": false}` no `PATCH /flags/{key}`.

**Avaliar flag**

```http
GET /feature-flag/v1/flags/checkout_v2/evaluate?userId=u_123&env=staging
```

```json
{
  "flagName": "checkout_v2",
  "enabled": true,
  "type": "ROLLOUT",
  "rollout": 30
}
```

**Listar com filtros**

```
GET /flags?service=checkout-api&env=prod&type=BOOLEAN&q=checkout
```

### Tipos de flag (`FlagType`)

| Tipo          | Comportamento                                                              |
|---------------|----------------------------------------------------------------------------|
| `BOOLEAN`     | Ligado ou desligado globalmente                                             |
| `ROLLOUT`     | Ativo para uma % dos usuários, determinada por hash de `userId + flagName` |
| `MULTIVARIATE`| Reservado para variantes futuras                                           |

### Lógica de avaliação

1. `enabled = false` → retorna `false` (master switch)
2. `env` informado e presente no mapa `environments` → usa o valor do ambiente
3. `env` informado e ausente no mapa → retorna `false` (não configurado para esse ambiente)
4. Sem `env` → usa o `enabled` global

## Eventos Kafka

Todas as mutações publicam no tópico `flag.events`. O campo `action` distingue o tipo do evento.

| `action`  | Quando                              |
|-----------|-------------------------------------|
| `CREATED` | Flag criada                         |
| `UPDATED` | Metadados atualizados               |
| `ENABLED` | Flag passou a valer em um ambiente; o campo `environment` diz qual |
| `DISABLED` | Flag deixou de valer em um ambiente; o campo `environment` diz qual |
| `DELETED` | Flag removida                       |

Uma alteração gera um evento para cada ambiente que mudou para as aplicações, inclusive quando a mudança vem da chave geral. Se nada mudou, nenhum evento é gerado.

Cada evento traz `eventId`, `occurredAt` e `correlator`, definidos quando a mudança é gravada. Ele é salvo no banco junto com a mudança e enviado em seguida; com o Kafka fora do ar, espera e sai quando ele voltar.

A partition key é `{workspaceId}.{serviceName}.{flagName}`, garantindo ordem dos eventos por flag.

## Arquitetura

Arquitetura hexagonal (ports & adapters):

```
src/main/java/cassio/featureflags/
├── domain/               # FeatureFlag, FlagType, EvaluationContext/Result
├── application/
│   ├── port/in/          # FeatureFlagUseCase (commands, queries)
│   ├── port/out/         # FeatureFlagRepository, FlagEventPublisher
│   └── FeatureFlagService.java
└── adapter/
    ├── in/web/           # REST controller, requests, responses, security
    └── out/
        ├── persistence/  # JPA entity, Flyway migrations
        └── messaging/    # Kafka producer
```

## No cluster

As variáveis que não são segredo ficam em `k8s/common.env`. Para mudar só um valor, faça o merge na `main` com um commit `chore` (não gera versão) e rode o job `deploy` do Jenkins com o serviço e a versão em branco. Todo deploy, automático ou manual, usa as variáveis da `main` daquele momento. Senhas e secrets vêm dos Secrets do cluster.

## Testes

```bash
# Unitários (sem Docker)
./mvnw test -Dtest="FeatureFlagControllerTest,FeatureFlagServiceTest,FlagEventKafkaAdapterTest"

# Integração (requer Docker para Testcontainers)
./mvnw test -Dtest="FeatureFlagPersistenceAdapterTest,FeatureFlagsApplicationTests"

# Gerar spec OpenAPI (requer Docker)
./mvnw test -Dtest=OpenApiSpecGeneratorTest

# Todos
./mvnw verify
```

| Tipo | Ferramentas | Exemplo |
|------|-------------|---------|
| Web slice | `@WebMvcTest` + MockMvc | `FeatureFlagControllerTest` |
| Serviço (unit) | JUnit 5 + Mockito | `FeatureFlagServiceTest` |
| Messaging (unit) | Mockito | `FlagEventKafkaAdapterTest` |
| Persistência (integr.) | Testcontainers (PostgreSQL + Kafka) | `FeatureFlagPersistenceAdapterTest` |
| Smoke test | Testcontainers (PostgreSQL + Kafka) | `FeatureFlagsApplicationTests` |
| OpenAPI spec | `@SpringBootTest` + MockMvc + Testcontainers | `OpenApiSpecGeneratorTest` |

## Contexto no ecossistema Switchboard

```
Fase 1 — ms-feature-flags          ✅ este serviço
Fase 2 — ms-workspace-management   ✅ concluída
Fase 3 — ms-auth                   ✅ concluída
Fase 3.1 — Adaptar ms-workspace para ms-auth  ✅ concluída
Fase 3.2 — Adaptar ms-feature-flags para ms-auth  ✅ concluída
Fase 4   — Spring Cloud Gateway    ✅ concluída
Fase 4.1 — OpenAPI specs + pipelines  ✅ este serviço incluído
Fase 4.2 — Dockerfiles             ⏳
Fase 5   — ms-audit                ⏳
Fase 6   — ms-dashboard (BFF)      ⏳
```

Documentação completa da plataforma: [`platform-ops/docs/architecture`](https://github.com/CassioCintra/platform-ops/blob/main/docs/architecture/README.md)
