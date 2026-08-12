# M1-1: 编辑协议地基(草稿/锁/幂等操作批次/ETag) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 `RevisionModule` 后端基础设施:草稿(`MapRevision`)创建、单人独占编辑锁(获取/心跳续期/过期/释放)、幂等操作批次提交、基于版本号的乐观并发冲突检测(ETag)、审计留痕——完全不解释 `type`/`payload` 的语义,把这部分留给 M1-2。

**Architecture:** `RevisionModule`(`com.hdmapstudio.studioapi.revision` 包)只管操作日志:`edit_operation` 表按 `operationId` 幂等去重、原样存 `type`/`payload`。锁与版本号(乐观并发)存在 `map_revision` 表上。`RevisionService` 是唯一入口,`FeatureModule`(M1-2)将来直接调用其 `submitOperations` 方法完成锁/版本校验,不重新实现这套逻辑。`SessionModule` 新增一个方法把会话状态从 `ASSET_INGESTED` 推进到 `EDITING`。

**Tech Stack:** Spring Boot 3 / Java 21、PostgreSQL 16(Spring Data JDBC)、Flyway、JWT(复用 M0-2 `JwtService`)、openapi-typescript(TS 契约生成)、openapi-generator-maven-plugin(Java 契约生成)。

## Global Constraints

- 编辑锁 TTL 45 秒,前端心跳续期间隔 15 秒(本计划只实现后端;前端心跳定时器是 M1-4 的工作)。
- 操作批次整批原子提交:要么全部新操作写入且版本号 `+1`,要么因锁/版本冲突整批都不写入,不允许"批次内部分应用"的中间态。
- `operationId` 幂等去重粒度是单个操作,不是整批;批次内出现重复 `operationId`(客户端 bug)也要正确去重,不能因唯一约束冲突而 500。
- 版本号(`version`)是 `MapRevision` 上单调递增的 `bigint`,冲突检测用简单整数比较,不引入向量时钟/CRDT。
- 所有写操作(`lock`/`operations`)必须记录 `actor_subject`(取自 JWT)与时间戳。
- `RevisionModule` 不解析 `edit_operation.type`/`payload` 的语义,不依赖任何具体特征类型。
- 先扩展 `packages/contracts/openapi/studio-api.yaml`,再实现 Java 后端(既有模式)。
- 跨模块访问遵循既有约定:通过对方 Service 的公开方法访问,不直接持有对方的 Repository(参照 `AssetService` 通过 `SessionService` 访问会话)。

---

## 文件结构总览

```text
packages/contracts/
├── openapi/studio-api.yaml              # 新增 schema/路径/错误码(Modify)
├── src/index.ts                         # 新增类型导出(Modify)
└── src/__typecheck__/revision.typecheck.ts  # 新增(Create)

services/studio-api/
├── src/main/resources/db/migration/
│   └── V2__revision_module.sql          # 新增(Create)
├── src/main/java/com/hdmapstudio/studioapi/
│   ├── revision/
│   │   ├── MapRevisionEntity.java       # 新增(Create)
│   │   ├── MapRevisionRepository.java   # 新增(Create)
│   │   ├── EditOperationEntity.java     # 新增(Create)
│   │   ├── EditOperationRepository.java # 新增(Create)
│   │   ├── RevisionService.java         # 新增(Create)
│   │   └── RevisionController.java      # 新增(Create)
│   ├── session/SessionService.java      # 新增 markEditingStarted 方法(Modify)
│   └── common/GlobalExceptionHandler.java  # 新增两个 handler(Modify)
├── src/test/java/com/hdmapstudio/studioapi/
│   ├── FlywayMigrationTest.java         # 断言新增两张表(Modify)
│   ├── contracts/GeneratedContractsSmokeTest.java  # 新增断言(Modify)
│   └── revision/RevisionApiIntegrationTest.java    # 新增(Create)
```

---

### Task 1: Contracts 扩展

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Modify: `packages/contracts/src/index.ts`
- Create: `packages/contracts/src/__typecheck__/revision.typecheck.ts`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`

**Interfaces:**
- Produces: TS 类型 `MapRevision`/`AcquireLockResponse`/`SubmitOperationsRequest`/`EditOperationInput`/`SubmitOperationsResponse`(供 Task 2-6 及后续 M1-4 前端使用);Java 生成类 `com.hdmapstudio.studioapi.contracts.{MapRevision,AcquireLockResponse,SubmitOperationsRequest,EditOperationInput,SubmitOperationsResponse}`(供 Task 3-6 的 `RevisionService`/`RevisionController` 使用);`ErrorCode` 新增 `REVISION_NOT_FOUND`/`LOCK_CONFLICT`/`REVISION_CONFLICT`。

- [ ] **Step 1: 在 `packages/contracts/openapi/studio-api.yaml` 的 `ErrorCode` 枚举中新增三个错误码**

找到:
```yaml
    ErrorCode:
      type: string
      enum:
        - UNAUTHORIZED
        - FORBIDDEN
        - PROJECT_NOT_FOUND
        - SESSION_NOT_FOUND
        - ASSET_NOT_FOUND
        - ASSET_HASH_MISMATCH
        - ASSET_COORDINATE_ORIGIN_MISSING
        - ASSET_INCOMPLETE
        - MANIFEST_NOT_READY
        - VALIDATION_ERROR
        - INTERNAL_ERROR
```

改为:
```yaml
    ErrorCode:
      type: string
      enum:
        - UNAUTHORIZED
        - FORBIDDEN
        - PROJECT_NOT_FOUND
        - SESSION_NOT_FOUND
        - ASSET_NOT_FOUND
        - ASSET_HASH_MISMATCH
        - ASSET_COORDINATE_ORIGIN_MISSING
        - ASSET_INCOMPLETE
        - MANIFEST_NOT_READY
        - REVISION_NOT_FOUND
        - LOCK_CONFLICT
        - REVISION_CONFLICT
        - VALIDATION_ERROR
        - INTERNAL_ERROR
```

- [ ] **Step 2: 在 `components.parameters` 里新增 `RevisionId`,`components.responses` 里新增 `Conflict`**

找到:
```yaml
    SessionId:
      name: sessionId
      in: path
      required: true
      schema:
        type: string
        format: uuid

  responses:
```

改为:
```yaml
    SessionId:
      name: sessionId
      in: path
      required: true
      schema:
        type: string
        format: uuid
    RevisionId:
      name: revisionId
      in: path
      required: true
      schema:
        type: string
        format: uuid

  responses:
```

找到:
```yaml
    NotFound:
      description: 资源不存在
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"

  schemas:
```

改为:
```yaml
    NotFound:
      description: 资源不存在
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"
    Conflict:
      description: 锁冲突(LOCK_CONFLICT)或版本冲突(REVISION_CONFLICT),见响应体 code 字段
      content:
        application/json:
          schema:
            $ref: "#/components/schemas/ApiError"

  schemas:
```

- [ ] **Step 3: 在 `paths` 顶层(`/map-projects` 之前)新增四个路径**

找到:
```yaml
paths:
  /map-projects:
```

改为:
```yaml
paths:
  /map-sessions/{sessionId}/revision/lock:
    post:
      operationId: acquireOrRenewRevisionLock
      summary: 获取或续期草稿编辑锁(若会话尚无草稿则原子创建)
      security:
        - bearerAuth: [MAP_EDITOR]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      responses:
        "200":
          description: 锁已获取或续期
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/AcquireLockResponse"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
        "409":
          $ref: "#/components/responses/Conflict"

  /map-revisions/{revisionId}:
    get:
      operationId: getMapRevision
      summary: 读取草稿详情(版本号、锁状态)
      security:
        - bearerAuth:
            [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/RevisionId"
      responses:
        "200":
          description: 草稿详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapRevision"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-revisions/{revisionId}/lock:
    delete:
      operationId: releaseRevisionLock
      summary: 释放草稿编辑锁
      security:
        - bearerAuth: [MAP_EDITOR]
      parameters:
        - $ref: "#/components/parameters/RevisionId"
        - name: X-Lock-Token
          in: header
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "204":
          description: 锁已释放
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
        "409":
          $ref: "#/components/responses/Conflict"

  /map-revisions/{revisionId}/operations:
    post:
      operationId: submitRevisionOperations
      summary: 幂等提交一批编辑操作,整批原子应用,版本号冲突检测
      security:
        - bearerAuth: [MAP_EDITOR]
      parameters:
        - $ref: "#/components/parameters/RevisionId"
        - name: X-Lock-Token
          in: header
          required: true
          schema:
            type: string
            format: uuid
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/SubmitOperationsRequest"
      responses:
        "200":
          description: 操作批次已应用(或识别为纯重试)
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/SubmitOperationsResponse"
        "400":
          $ref: "#/components/responses/BadRequest"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
        "409":
          $ref: "#/components/responses/Conflict"

  /map-projects:
```

- [ ] **Step 4: 在文件末尾(`ChunkManifest` schema 之后)追加五个新 schema**

用 Edit 工具在文件末尾追加(找到 `ChunkManifest` schema 结尾的 `$ref: "#/components/schemas/TrajectoryKeyframe"` 这一行,在其后新增):

```yaml

    MapRevision:
      type: object
      required: [id, sessionId, version, createdAt, updatedAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        sessionId:
          type: string
          format: uuid
        version:
          type: integer
          format: int64
        lockHolderSubject:
          type: string
          nullable: true
        lockExpiresAt:
          type: string
          format: date-time
          nullable: true
        createdAt:
          type: string
          format: date-time
          readOnly: true
        updatedAt:
          type: string
          format: date-time
          readOnly: true

    AcquireLockResponse:
      type: object
      required: [revisionId, lockToken, expiresAt, version]
      properties:
        revisionId:
          type: string
          format: uuid
        lockToken:
          type: string
          format: uuid
        expiresAt:
          type: string
          format: date-time
        version:
          type: integer
          format: int64

    EditOperationInput:
      type: object
      required: [operationId, type, payload]
      properties:
        operationId:
          type: string
          format: uuid
        type:
          type: string
        payload:
          type: object
          additionalProperties: true

    SubmitOperationsRequest:
      type: object
      required: [expectedVersion, operations]
      properties:
        expectedVersion:
          type: integer
          format: int64
        operations:
          type: array
          items:
            $ref: "#/components/schemas/EditOperationInput"

    SubmitOperationsResponse:
      type: object
      required: [version, appliedCount]
      properties:
        version:
          type: integer
          format: int64
        appliedCount:
          type: integer
```

- [ ] **Step 5: 更新 `packages/contracts/src/index.ts` 新增类型导出**

在文件末尾追加:
```typescript
export type MapRevision = components["schemas"]["MapRevision"];
export type AcquireLockResponse = components["schemas"]["AcquireLockResponse"];
export type EditOperationInput = components["schemas"]["EditOperationInput"];
export type SubmitOperationsRequest =
  components["schemas"]["SubmitOperationsRequest"];
export type SubmitOperationsResponse =
  components["schemas"]["SubmitOperationsResponse"];
```

- [ ] **Step 6: 创建 `packages/contracts/src/__typecheck__/revision.typecheck.ts`**

```typescript
import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SubmitOperationsRequest,
  SubmitOperationsResponse,
} from "../index.js";

// 断言 1:MapRevision 必须携带版本号与锁状态字段。
const sampleRevision: MapRevision = {
  id: "11111111-1111-1111-1111-111111111111",
  sessionId: "22222222-2222-2222-2222-222222222222",
  version: 0,
  lockHolderSubject: null,
  lockExpiresAt: null,
  createdAt: "2026-08-12T00:00:00Z",
  updatedAt: "2026-08-12T00:00:00Z",
};

// 断言 2:AcquireLockResponse 必须同时带回 revisionId 与 lockToken——
// 获取锁的第一次调用可能同时是"创建草稿"的时刻,前端此前不知道 revisionId。
const sampleLockResponse: AcquireLockResponse = {
  revisionId: sampleRevision.id,
  lockToken: "33333333-3333-3333-3333-333333333333",
  expiresAt: "2026-08-12T00:00:45Z",
  version: 0,
};

// 断言 3:EditOperationInput.payload 是自由格式对象,RevisionModule 不解析其内容。
const sampleOperation: EditOperationInput = {
  operationId: "44444444-4444-4444-4444-444444444444",
  type: "NOOP",
  payload: { anything: "goes here" },
};

// 断言 4:SubmitOperationsRequest 带 expectedVersion,用于乐观并发冲突检测。
const sampleRequest: SubmitOperationsRequest = {
  expectedVersion: 0,
  operations: [sampleOperation],
};

// 断言 5:SubmitOperationsResponse 回传新版本号与实际应用的操作数
// (纯重试场景 appliedCount 为 0,不代表提交失败)。
const sampleResponse: SubmitOperationsResponse = {
  version: 1,
  appliedCount: 1,
};

void sampleRevision;
void sampleLockResponse;
void sampleRequest;
void sampleResponse;
```

- [ ] **Step 7: 运行 TS 契约生成与类型检查**

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: 无错误退出。

- [ ] **Step 8: 在 `GeneratedContractsSmokeTest.java` 追加断言,验证 Java 端生成的模型形状**

找到现有文件末尾的:
```java
        assertThat(asset.getSha256()).hasSize(64);
        assertThat(asset.getOrigin().getSrid()).isEqualTo(4547);
    }
}
```

在 `pointCloudAssetCarriesHashAndOrigin` 方法的闭合 `}` 之后、类的闭合 `}` 之前插入新测试方法(即把最后两行 `    }\n}` 替换为下面这段 + `    }\n}`):

```java
    @Test
    void mapRevisionCarriesVersionForOptimisticConcurrency() {
        MapRevision revision = new MapRevision();
        revision.setVersion(0L);
        revision.setLockHolderSubject(null);

        // AcquireLockResponse 是独立顶层类型,不是 MapRevision 的字段子集——
        // 获取锁时前端还不知道 revisionId,只能从这个响应里第一次拿到。
        AcquireLockResponse lockResponse = new AcquireLockResponse();
        lockResponse.setVersion(0L);

        // EditOperationInput.payload 生成为 Map<String, Object>(与 ApiError.details
        // 用的自由格式对象是同一种 openapi-generator 映射方式)。
        EditOperationInput operation = new EditOperationInput();
        operation.setType("NOOP");
        operation.setPayload(java.util.Map.of("k", "v"));

        assertThat(revision.getVersion()).isEqualTo(0L);
        assertThat(lockResponse.getVersion()).isEqualTo(0L);
        assertThat(operation.getPayload()).containsEntry("k", "v");
    }
```

在文件顶部的 import 区新增:
```java
import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.MapRevision;
```

- [ ] **Step 9: 运行 Java 契约生成与冒烟测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=GeneratedContractsSmokeTest -DfailIfNoTests=false`
Expected: 3 tests(含新增的一个), 0 failures。

- [ ] **Step 10: Commit**

```bash
git add packages/contracts/openapi/studio-api.yaml packages/contracts/src/index.ts \
  packages/contracts/src/__typecheck__/revision.typecheck.ts \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java
git commit -m "feat(contracts): M1-1 编辑协议 schema(MapRevision/锁/操作批次)"
```

---

### Task 2: Flyway 迁移 —— map_revision / edit_operation 表

**Files:**
- Create: `services/studio-api/src/main/resources/db/migration/V2__revision_module.sql`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`

**Interfaces:**
- Produces: 数据库表 `map_revision`(id/session_id/version/lock_token/lock_holder_subject/lock_expires_at/created_at/updated_at)、`edit_operation`(id/revision_id/sequence/type/payload/actor_subject/created_at)——Task 3-6 的 Entity/Repository 直接映射这两张表。

- [ ] **Step 1: 在 `FlywayMigrationTest.java` 的断言里新增两张表名(RED)**

找到:
```java
            assertThat(tableNames).contains("map_project", "map_session", "point_cloud_asset");
```

改为:
```java
            assertThat(tableNames)
                    .contains(
                            "map_project",
                            "map_session",
                            "point_cloud_asset",
                            "map_revision",
                            "edit_operation");
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest -DfailIfNoTests=false`
Expected: FAIL(实际表集合里没有 `map_revision`/`edit_operation`)。

- [ ] **Step 3: 创建迁移文件 `V2__revision_module.sql`**

```sql
-- map_revision:一个会话对应一个活跃草稿(MVP 不支持分支/多草稿并存)。
-- version 是单调递增版本号,充当乐观并发的 ETag;lock_* 三列共同表示当前锁状态,
-- 未持有锁时三列均为 NULL。
CREATE TABLE map_revision (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id UUID NOT NULL REFERENCES map_session (id),
    version BIGINT NOT NULL DEFAULT 0,
    lock_token UUID,
    lock_holder_subject TEXT,
    lock_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (session_id)
);

-- edit_operation:追加写的操作日志。id 是客户端生成的 operationId,天然充当
-- 幂等去重键(同一 id 只会被插入一次)。type/payload 原样存储,RevisionModule
-- 不解析其内容——语义由 M1-2 的 FeatureModule 定义。
CREATE TABLE edit_operation (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    sequence BIGINT NOT NULL,
    type TEXT NOT NULL,
    -- 用 TEXT 而不是 JSONB:Spring Data JDBC 没有内置的 JSONB 类型转换,
    -- 引入自定义 Converter 对 M1 阶段"整存整取、不查询 JSON 内部字段"的
    -- 需求是不必要的复杂度(YAGNI)。写入前由 RevisionService 用 Jackson
    -- 序列化成字符串。
    payload TEXT NOT NULL,
    actor_subject TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_edit_operation_revision_sequence
    ON edit_operation (revision_id, sequence);
```

- [ ] **Step 4: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest -DfailIfNoTests=false`
Expected: PASS(1 test)。

- [ ] **Step 5: Commit**

```bash
git add services/studio-api/src/main/resources/db/migration/V2__revision_module.sql \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
git commit -m "feat(studio-api): V2 迁移新增 map_revision/edit_operation 表"
```

---

### Task 3: 锁获取与续期

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/MapRevisionEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/MapRevisionRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java`

**Interfaces:**
- Consumes: `SessionService.getSessionOrThrow(UUID)`(已存在,校验会话存在)、`SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper)`(已存在的测试夹具)、`JwtTestSupport.tokenFor(jwtService, subject, roles...)`(已存在)
- Produces: `RevisionService.acquireOrRenewLock(UUID sessionId, String actorSubject): AcquireLockResponse`——Task 4/5/6 的 `releaseLock`/`submitOperations`/`getRevisionOrThrow` 都依赖同一个 `MapRevisionEntity`/`MapRevisionRepository`;`SessionService.markEditingStarted(UUID sessionId): void`——本任务新增,供 `RevisionService` 调用。

- [ ] **Step 1: 写失败测试(RED)`RevisionApiIntegrationTest.java`**

```java
package com.hdmapstudio.studioapi.revision;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * RevisionModule 端到端集成测试(M1-1)。
 *
 * <p>覆盖 CLAUDE.md 要求的三类场景:锁冲突、操作幂等、ETag(版本号)冲突。
 * 本任务先覆盖锁的获取/续期部分。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class RevisionApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private MapRevisionRepository revisionRepository;

    @Test
    void acquiringLockOnFreshSessionCreatesRevisionAndTransitionsToEditing() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.revisionId").isNotEmpty())
                .andExpect(jsonPath("$.lockToken").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());

        // 会话状态应从 ASSET_INGESTED 推进到 EDITING。
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.status").value("EDITING"));
    }

    @Test
    void sameHolderReacquiringLockRenewsWithoutChangingToken() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String firstResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String firstToken = objectMapper.readTree(firstResponse).get("lockToken").asText();

        String secondResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String secondToken = objectMapper.readTree(secondResponse).get("lockToken").asText();

        org.assertj.core.api.Assertions.assertThat(secondToken).isEqualTo(firstToken);
    }

    @Test
    void differentActorAcquiringHeldLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + firstEditorToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void differentActorCanAcquireLockAfterItExpires() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + firstEditorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        // 不真的等 45 秒 TTL:直接通过仓储把 lockExpiresAt 改到过去,
        // 模拟"心跳续期停了、锁已过期"这个状态,而不依赖真实时间流逝。
        MapRevisionEntity entity = revisionRepository.findById(java.util.UUID.fromString(revisionId)).orElseThrow();
        entity.setLockExpiresAt(java.time.Instant.now().minusSeconds(1));
        revisionRepository.save(entity);

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lockToken").isNotEmpty());
    }

    @Test
    void acquiringLockOnNonExistentSessionReturns404() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post(
                        "/api/v1/map-sessions/{sessionId}/revision/lock",
                        "11111111-1111-1111-1111-111111111111")
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void nonEditorRoleCannotAcquireLock() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: 编译失败或 404(端点/类都还不存在)。

- [ ] **Step 3: 创建 `MapRevisionEntity.java`**

```java
package com.hdmapstudio.studioapi.revision;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_revision 表的实体映射(M1-1 RevisionModule)。
 *
 * <p>id 由数据库 {@code DEFAULT gen_random_uuid()} 生成(不在 Java 侧手动赋值),
 * 与 {@code MapSessionEntity}/{@code MapProjectEntity} 保持同样的约定,
 * 使 Spring Data JDBC 能按"id 是否为 null"正确识别新增 vs 更新。
 *
 * <p>lock_token/lock_holder_subject/lock_expires_at 三列共同表示锁状态,
 * 未持有锁时三者均为 null。
 */
@Table("map_revision")
public class MapRevisionEntity {

    @Id private UUID id;
    private UUID sessionId;
    private long version;
    private UUID lockToken;
    private String lockHolderSubject;
    private Instant lockExpiresAt;
    private Instant createdAt;
    private Instant updatedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSessionId() { return sessionId; }
    public void setSessionId(UUID sessionId) { this.sessionId = sessionId; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public UUID getLockToken() { return lockToken; }
    public void setLockToken(UUID lockToken) { this.lockToken = lockToken; }
    public String getLockHolderSubject() { return lockHolderSubject; }
    public void setLockHolderSubject(String lockHolderSubject) { this.lockHolderSubject = lockHolderSubject; }
    public Instant getLockExpiresAt() { return lockExpiresAt; }
    public void setLockExpiresAt(Instant lockExpiresAt) { this.lockExpiresAt = lockExpiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
```

- [ ] **Step 4: 创建 `MapRevisionRepository.java`**

```java
package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * map_revision 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findBySessionId(UUID)} 是派生查询方法:MVP 阶段一个会话只有
 * 一个草稿(表上有 UNIQUE(session_id) 约束保证),用于"获取锁时若草稿不存在则创建"。
 */
public interface MapRevisionRepository extends CrudRepository<MapRevisionEntity, UUID> {
    Optional<MapRevisionEntity> findBySessionId(UUID sessionId);
}
```

- [ ] **Step 5: 在 `SessionService.java` 新增 `markEditingStarted` 方法**

在 `getSessionEntityOrThrow` 方法之后插入:

```java
    /**
     * 将会话状态从 ASSET_INGESTED 推进到 EDITING(RevisionModule 首次为该会话
     * 创建草稿、成功获取编辑锁时调用)。已经是 EDITING 或更晚状态时不做任何
     * 改动,保证重复调用幂等——RevisionModule 只在"发现草稿不存在、新建"这
     * 一条路径调用它,但幂等性让这个方法本身不必依赖调用方保证只调一次。
     */
    public void markEditingStarted(UUID sessionId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        if (SessionStatus.ASSET_INGESTED.getValue().equals(entity.getStatus())) {
            entity.setStatus(SessionStatus.EDITING.getValue());
            sessionRepository.save(entity);
        }
    }
```

- [ ] **Step 6: 创建 `RevisionService.java`(先只含 `acquireOrRenewLock`,其余方法在 Task 4-6 补齐)**

```java
package com.hdmapstudio.studioapi.revision;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * RevisionModule 业务服务(M1-1)。
 *
 * <p>只管草稿/锁/版本号/操作日志的"日志层"逻辑,完全不解释
 * {@code edit_operation.type}/{@code payload} 的语义——这是刻意的模块边界,
 * M1-2 的 FeatureModule 会直接调用本类方法完成锁/版本校验,不会修改本类
 * 任何一行代码。
 */
@Service
public class RevisionService {

    /** 编辑锁 TTL。前端心跳续期间隔(15 秒)是 M1-4 的职责,这里只定义后端 TTL。 */
    private static final Duration LOCK_TTL = Duration.ofSeconds(45);

    private final MapRevisionRepository revisionRepository;
    private final SessionService sessionService;

    public RevisionService(
            MapRevisionRepository revisionRepository, SessionService sessionService) {
        this.revisionRepository = revisionRepository;
        this.sessionService = sessionService;
    }

    /**
     * 获取或续期编辑锁。若该会话尚无草稿,原子创建一个(version=0)并把会话状态
     * 推进到 EDITING。
     *
     * <p>行为(按 entity 是否新建、锁是否被他人持有且未过期 两个维度分支):
     * <ul>
     *   <li>会话不存在 → 委托 {@link SessionService#getSessionOrThrow} 抛 404 SESSION_NOT_FOUND;</li>
     *   <li>无锁、或锁已过期、或新建草稿 → 签发新 lockToken;</li>
     *   <li>锁被同一 actorSubject 持有且未过期 → 续期,lockToken 不变;</li>
     *   <li>锁被别的 actorSubject 持有且未过期 → 409 LOCK_CONFLICT。</li>
     * </ul>
     */
    public AcquireLockResponse acquireOrRenewLock(UUID sessionId, String actorSubject) {
        sessionService.getSessionOrThrow(sessionId);

        Instant now = Instant.now();
        MapRevisionEntity entity = revisionRepository.findBySessionId(sessionId).orElse(null);
        boolean isNewRevision = entity == null;

        if (isNewRevision) {
            entity = new MapRevisionEntity();
            entity.setSessionId(sessionId);
            entity.setVersion(0L);
            entity.setCreatedAt(now);
        }

        boolean lockActive =
                !isNewRevision
                        && entity.getLockToken() != null
                        && entity.getLockExpiresAt().isAfter(now);
        if (lockActive && !entity.getLockHolderSubject().equals(actorSubject)) {
            throw new ApiException(
                    ErrorCode.LOCK_CONFLICT,
                    HttpStatus.CONFLICT,
                    "草稿正被 " + entity.getLockHolderSubject() + " 编辑中");
        }

        // 新建草稿、或旧锁已过期/从未持有过锁:签发新令牌;
        // 锁被同一持有者持有且未过期(lockActive=true 且未抛异常到这里):续期,保留原令牌。
        if (!lockActive) {
            entity.setLockToken(UUID.randomUUID());
        }
        entity.setLockHolderSubject(actorSubject);
        entity.setLockExpiresAt(now.plus(LOCK_TTL));
        entity.setUpdatedAt(now);
        MapRevisionEntity saved = revisionRepository.save(entity);

        if (isNewRevision) {
            sessionService.markEditingStarted(sessionId);
        }

        AcquireLockResponse response = new AcquireLockResponse();
        response.setRevisionId(saved.getId());
        response.setLockToken(saved.getLockToken());
        response.setExpiresAt(saved.getLockExpiresAt().atOffset(ZoneOffset.UTC));
        response.setVersion(saved.getVersion());
        return response;
    }
}
```

- [ ] **Step 7: 创建 `RevisionController.java`(先只含锁获取端点)**

```java
package com.hdmapstudio.studioapi.revision;

import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * RevisionModule HTTP 端点(M1-1)。
 *
 * <p>编辑相关端点统一要求 MAP_EDITOR 角色——M1 阶段"单人直接 3D 编辑"只有
 * 这一个角色能写草稿,MAP_REVIEWER/DEPLOYMENT_MANAGER/SYSTEM_WORKER 均无
 * 写权限(与 M0 GatewayModule/SessionModule 的角色矩阵一致,见蓝图 7.1)。
 */
@RestController
@RequestMapping("/api/v1")
public class RevisionController {

    private final RevisionService revisionService;

    public RevisionController(RevisionService revisionService) {
        this.revisionService = revisionService;
    }

    /** 获取或续期编辑锁。actorSubject 取自 JWT subject(JwtAuthenticationFilter 注入)。 */
    @PostMapping("/map-sessions/{sessionId}/revision/lock")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public AcquireLockResponse acquireOrRenewLock(
            @PathVariable UUID sessionId, Authentication authentication) {
        return revisionService.acquireOrRenewLock(sessionId, authentication.getName());
    }
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(6 tests)。

- [ ] **Step 9: 运行 studio-api 全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: BUILD SUCCESS,全部测试通过。

- [ ] **Step 10: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/MapRevisionEntity.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/MapRevisionRepository.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java
git commit -m "feat(studio-api): RevisionModule 编辑锁获取与续期"
```

---

### Task 4: 锁释放 + 缺失请求头的错误处理兜底

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/GlobalExceptionHandler.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java`

**Interfaces:**
- Produces: `RevisionService.releaseLock(UUID revisionId, UUID lockToken): void`;`requireValidLock(MapRevisionEntity, UUID)` 私有辅助方法——Task 5 的 `submitOperations` 会复用同一段校验逻辑。

- [ ] **Step 1: 写失败测试(RED)——追加到 `RevisionApiIntegrationTest.java`**

```java
    @Test
    void releasingHeldLockSucceedsAndAllowsImmediateReacquisitionByOthers() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + firstEditorToken))
                .andReturn().getResponse().getContentAsString();
        var lockJson = objectMapper.readTree(lockResponse);
        String revisionId = lockJson.get("revisionId").asText();
        String lockToken = lockJson.get("lockToken").asText();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + firstEditorToken)
                        .header("X-Lock-Token", lockToken))
                .andExpect(status().isNoContent());

        // 释放后,另一个用户应该能立即获取到锁(不受之前持有者影响)。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isOk());
    }

    @Test
    void releasingWithMismatchedLockTokenReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", "99999999-9999-9999-9999-999999999999"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void releasingWithoutLockTokenHeaderReturns400WithApiErrorBody() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        // 缺失必填的 X-Lock-Token 头:必须落到 GlobalExceptionHandler,
        // 返回契约里的 ApiError JSON,而不是 Spring 默认的空/HTML 400 页面。
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: 新增 3 个用例 FAIL(端点还没有 `DELETE .../lock`,且缺 header 时会穿透到 Spring 默认错误页,不是 ApiError JSON)。

- [ ] **Step 3: 在 `RevisionService.java` 追加 `releaseLock` 与私有辅助方法 `requireValidLock`**

在 `acquireOrRenewLock` 方法之后插入:

```java
    /**
     * 释放编辑锁。要求携带当前持有的 lockToken——不匹配或已过期都视为
     * LOCK_CONFLICT(避免释放掉别人刚获取的新锁,或对一个已经不存在的锁
     * 报出误导性的成功)。
     */
    public void releaseLock(UUID revisionId, UUID lockToken) {
        MapRevisionEntity entity = getRevisionEntityOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        entity.setLockToken(null);
        entity.setLockHolderSubject(null);
        entity.setLockExpiresAt(null);
        entity.setUpdatedAt(Instant.now());
        revisionRepository.save(entity);
    }

    /** 按 ID 读取草稿实体,不存在抛 404 REVISION_NOT_FOUND。 */
    private MapRevisionEntity getRevisionEntityOrThrow(UUID revisionId) {
        return revisionRepository
                .findById(revisionId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        ErrorCode.REVISION_NOT_FOUND,
                                        HttpStatus.NOT_FOUND,
                                        "草稿不存在: " + revisionId));
    }

    /**
     * 校验调用方携带的 lockToken 与当前持有的锁匹配且未过期。
     * Task 5 的 submitOperations 复用这段校验,保证"提交操作"与"释放锁"
     * 走同一套锁有效性判定,不会出现两处逻辑不一致的漂移。
     */
    private void requireValidLock(MapRevisionEntity entity, UUID lockToken) {
        Instant now = Instant.now();
        boolean valid =
                entity.getLockToken() != null
                        && entity.getLockToken().equals(lockToken)
                        && entity.getLockExpiresAt() != null
                        && entity.getLockExpiresAt().isAfter(now);
        if (!valid) {
            throw new ApiException(
                    ErrorCode.LOCK_CONFLICT, HttpStatus.CONFLICT, "编辑锁未持有或已过期");
        }
    }
```

- [ ] **Step 4: 在 `RevisionController.java` 追加释放锁端点**

在 `acquireOrRenewLock` 方法之后插入:

```java
    /** 释放编辑锁。 */
    @DeleteMapping("/map-revisions/{revisionId}/lock")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public ResponseEntity<Void> releaseLock(
            @PathVariable UUID revisionId, @RequestHeader("X-Lock-Token") UUID lockToken) {
        revisionService.releaseLock(revisionId, lockToken);
        return ResponseEntity.noContent().build();
    }
```

新增 import(与现有 import 合并,按字母序插入):
```java
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestHeader;
```

- [ ] **Step 5: 在 `GlobalExceptionHandler.java` 新增缺失/类型不匹配请求头的兜底处理**

在 `handleValidation` 方法之后插入:

```java
    /**
     * 缺失必填请求头(如 X-Lock-Token):统一 400 + VALIDATION_ERROR。
     * 本类此前没有这个兜底(M0 阶段没有端点用到必填 header),M1-1 引入
     * X-Lock-Token 后第一次会触发——不补的话会穿透到 Spring 默认错误页,
     * 响应体不是契约里的 ApiError 形状。
     */
    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> handleMissingHeader(
            org.springframework.web.bind.MissingRequestHeaderException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, "缺少必填请求头: " + ex.getHeaderName()));
    }

    /**
     * 路径变量/请求头类型转换失败(如 X-Lock-Token 传了非 UUID 字符串):
     * 统一 400 + VALIDATION_ERROR,同样是为了避免穿透到 Spring 默认错误页。
     */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, "参数格式错误: " + ex.getName()));
    }
```

- [ ] **Step 6: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(9 tests)。

- [ ] **Step 7: 运行全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: BUILD SUCCESS。

- [ ] **Step 8: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/GlobalExceptionHandler.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java
git commit -m "feat(studio-api): RevisionModule 锁释放,补齐缺失请求头的错误处理兜底"
```

---

### Task 5: 操作批次提交 —— 幂等去重与版本冲突

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/EditOperationEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/EditOperationRepository.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java`

**Interfaces:**
- Consumes: `RevisionService` 内部私有的 `getRevisionEntityOrThrow`/`requireValidLock`(Task 4 已实现)
- Produces: `RevisionService.submitOperations(UUID revisionId, UUID lockToken, long expectedVersion, String actorSubject, List<EditOperationInput> operations): SubmitOperationsResponse`——M1-2 的 FeatureModule 将直接调用此方法。

- [ ] **Step 1: 写失败测试(RED)——追加到 `RevisionApiIntegrationTest.java`**

追加测试方法(沿用 Task 4 已经在用的 `org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(...)` 全限定写法,不需要再新增 import):

```java
    @Test
    void submittingNewOperationsAppliesAllAndIncrementsVersionOnce() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        String op2 = java.util.UUID.randomUUID().toString();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"NOOP","payload":{"a":1}},
                  {"operationId":"%s","type":"NOOP","payload":{"a":2}}
                ]}
                """.formatted(op1, op2);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(2));
    }

    @Test
    void resubmittingSameBatchIsPureRetryAndDoesNotBumpVersion() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"NOOP","payload":{}}
                ]}
                """.formatted(op1);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 网络抖动导致客户端不确定第一次请求是否送达,原样重放同一批次:
        // expectedVersion 仍传 0(客户端认知里的旧版本),服务端应该识别出这批
        // 操作全部已存在,直接返回当前版本(1),appliedCount=0,不报冲突。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(0));
    }

    @Test
    void mixedNewAndDuplicateOperationsOnlyAppliesNewOnes() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(op1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        String op2 = java.util.UUID.randomUUID().toString();
        // 第二批混合了已应用的 op1 和全新的 op2,还要用最新版本号(1)重新提交
        // ——expectedVersion 已经不是 0 了,前端应该先感知到第一批成功、更新
        // 本地版本号再打包下一批,这正是"整批原子提交、单个 ETag"设计要求
        // 客户端做的事。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}},
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(op1, op2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.appliedCount").value(1));
    }

    @Test
    void duplicateOperationIdWithinSameBatchIsDeduplicated() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        // 同一个 operationId 在同一批里出现两次(客户端 bug 场景):
        // 不应该因为主键冲突而 500,应该只应用一次。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{"first":true}},
                                  {"operationId":"%s","type":"NOOP","payload":{"second":true}}
                                ]}
                                """.formatted(op1, op1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(1));
    }

    @Test
    void submittingWithStaleExpectedVersionReturnsRevisionConflictAndAppliesNothing() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":99,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(java.util.UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));

        // 冲突后版本号必须原封不动(没有任何写入发生)。
        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void submittingOperationsWithoutValidLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", java.util.UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(java.util.UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    /** 测试内部小工具:获取锁并把 revisionId/lockToken 一起返回,减少重复代码。 */
    private record AcquiredLock(String revisionId, String lockToken) {}

    private AcquiredLock acquireLock(String sessionId, String editorToken) throws Exception {
        String response = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        var json = objectMapper.readTree(response);
        return new AcquiredLock(json.get("revisionId").asText(), json.get("lockToken").asText());
    }
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: 新增 6 个用例 FAIL(`/operations` 端点不存在)。

- [ ] **Step 3: 创建 `EditOperationEntity.java`**

```java
package com.hdmapstudio.studioapi.revision;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * edit_operation 表的实体映射(M1-1 RevisionModule)。
 *
 * <p>主键 id 是客户端生成的 operationId(幂等去重键),不是数据库自增/默认值。
 * Spring Data JDBC 默认按"id 是否为 null"判断新增 vs 更新——客户端提供的
 * 非空 id 会被误判为"已存在,应执行 UPDATE"(实际不存在,UPDATE 匹配 0 行,
 * 数据静默丢失、不报错)。实现 {@link Persistable} 显式声明:通过无参构造器
 * 新建的实例(尚未持久化)永远是新增;只有 Spring Data JDBC 从数据库查询结果
 * 重建的实例(经由 {@link PersistenceCreator} 标注的构造器)才视为已存在。
 * 本模块从不修改已入库的操作记录(只追加),这个区分足够正确。
 */
@Table("edit_operation")
public class EditOperationEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private long sequence;
    private String type;
    private String payload;
    private String actorSubject;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public EditOperationEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public EditOperationEntity(
            UUID id,
            UUID revisionId,
            long sequence,
            String type,
            String payload,
            String actorSubject,
            Instant createdAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.sequence = sequence;
        this.type = type;
        this.payload = payload;
        this.actorSubject = actorSubject;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public long getSequence() { return sequence; }
    public void setSequence(long sequence) { this.sequence = sequence; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }
    public String getActorSubject() { return actorSubject; }
    public void setActorSubject(String actorSubject) { this.actorSubject = actorSubject; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
```

- [ ] **Step 4: 创建 `EditOperationRepository.java`**

```java
package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * edit_operation 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findFirstByRevisionIdOrderBySequenceDesc(UUID)} 用于提交新批次时
 * 确定下一个 sequence 起始值。{@link #findAllById(Iterable)}(继承自
 * CrudRepository)用于按 operationId 批量查询哪些操作已经存在,支撑幂等去重。
 */
public interface EditOperationRepository extends CrudRepository<EditOperationEntity, UUID> {
    Optional<EditOperationEntity> findFirstByRevisionIdOrderBySequenceDesc(UUID revisionId);
}
```

- [ ] **Step 5: 在 `RevisionService.java` 追加 `submitOperations` 方法及依赖**

修改构造器,新增 `EditOperationRepository` 与 `ObjectMapper` 依赖:

```java
    private final MapRevisionRepository revisionRepository;
    private final EditOperationRepository operationRepository;
    private final SessionService sessionService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public RevisionService(
            MapRevisionRepository revisionRepository,
            EditOperationRepository operationRepository,
            SessionService sessionService,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.revisionRepository = revisionRepository;
        this.operationRepository = operationRepository;
        this.sessionService = sessionService;
        this.objectMapper = objectMapper;
    }
```

在 `releaseLock` 方法之后插入:

```java
    /**
     * 幂等提交一批编辑操作。整批在一次调用里原子应用:锁校验和版本校验都
     * 通过后,才会真正写入 edit_operation 并推进 version;任一校验失败,
     * 不产生任何写入。
     *
     * <p>幂等去重发生在两个层面:(1)同一批次内按 operationId 去重(客户端 bug
     * 导致的批内重复,只应用一次);(2)跨请求去重——先查询哪些 operationId
     * 已经在数据库里,只应用没见过的。如果整批(去重后)都已存在,视为纯网络
     * 重试,直接返回当前 version,appliedCount=0,不再 +1。
     */
    public SubmitOperationsResponse submitOperations(
            UUID revisionId,
            UUID lockToken,
            long expectedVersion,
            String actorSubject,
            java.util.List<com.hdmapstudio.studioapi.contracts.EditOperationInput> operations) {
        MapRevisionEntity entity = getRevisionEntityOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        if (entity.getVersion() != expectedVersion) {
            throw new ApiException(
                    ErrorCode.REVISION_CONFLICT,
                    HttpStatus.CONFLICT,
                    "版本已过期,当前版本: " + entity.getVersion());
        }

        // 批内去重:同一 operationId 重复出现时只保留第一次。
        java.util.Map<UUID, com.hdmapstudio.studioapi.contracts.EditOperationInput> distinctByOperationId =
                new java.util.LinkedHashMap<>();
        for (var op : operations) {
            distinctByOperationId.putIfAbsent(op.getOperationId(), op);
        }

        java.util.Set<UUID> existingIds = new java.util.HashSet<>();
        operationRepository.findAllById(distinctByOperationId.keySet())
                .forEach(existing -> existingIds.add(existing.getId()));

        var newOps =
                distinctByOperationId.values().stream()
                        .filter(op -> !existingIds.contains(op.getOperationId()))
                        .toList();

        SubmitOperationsResponse response = new SubmitOperationsResponse();
        if (newOps.isEmpty()) {
            response.setVersion(entity.getVersion());
            response.setAppliedCount(0);
            return response;
        }

        long nextSequence =
                operationRepository
                        .findFirstByRevisionIdOrderBySequenceDesc(revisionId)
                        .map(op -> op.getSequence() + 1)
                        .orElse(0L);

        Instant now = Instant.now();
        java.util.List<EditOperationEntity> toSave = new java.util.ArrayList<>();
        for (var input : newOps) {
            EditOperationEntity op = new EditOperationEntity();
            op.setId(input.getOperationId());
            op.setRevisionId(revisionId);
            op.setSequence(nextSequence);
            nextSequence += 1;
            op.setType(input.getType());
            op.setPayload(writePayload(input));
            op.setActorSubject(actorSubject);
            op.setCreatedAt(now);
            toSave.add(op);
        }
        operationRepository.saveAll(toSave);

        entity.setVersion(entity.getVersion() + 1);
        entity.setUpdatedAt(now);
        MapRevisionEntity saved = revisionRepository.save(entity);

        response.setVersion(saved.getVersion());
        response.setAppliedCount(newOps.size());
        return response;
    }

    /** 把 payload(Map&lt;String,Object&gt;)序列化成字符串存入 TEXT 列。 */
    private String writePayload(com.hdmapstudio.studioapi.contracts.EditOperationInput input) {
        try {
            return objectMapper.writeValueAsString(input.getPayload());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "操作序列化失败");
        }
    }
```

新增 import(顶部 import 区):
```java
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
```

- [ ] **Step 6: 在 `RevisionController.java` 追加操作批次提交端点**

在 `releaseLock` 方法之后插入:

```java
    /** 幂等提交一批编辑操作。 */
    @PostMapping("/map-revisions/{revisionId}/operations")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public SubmitOperationsResponse submitOperations(
            @PathVariable UUID revisionId,
            @RequestHeader("X-Lock-Token") UUID lockToken,
            @jakarta.validation.Valid @RequestBody SubmitOperationsRequest request,
            Authentication authentication) {
        return revisionService.submitOperations(
                revisionId,
                lockToken,
                request.getExpectedVersion(),
                authentication.getName(),
                request.getOperations());
    }
```

新增 import:
```java
import com.hdmapstudio.studioapi.contracts.SubmitOperationsRequest;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import org.springframework.web.bind.annotation.RequestBody;
```

- [ ] **Step 7: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(15 tests)。

- [ ] **Step 8: 运行全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: BUILD SUCCESS。

- [ ] **Step 9: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/EditOperationEntity.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/EditOperationRepository.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java
git commit -m "feat(studio-api): RevisionModule 操作批次幂等提交与版本冲突检测"
```

---

### Task 6: 读取草稿端点

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java`

**Interfaces:**
- Produces: `RevisionService.getRevisionOrThrow(UUID revisionId): MapRevision`——M1-4 前端加载编辑页时用它读取当前版本号与锁状态。

- [ ] **Step 1: 写失败测试(RED)——追加到 `RevisionApiIntegrationTest.java`**

```java
    @Test
    void gettingRevisionReturnsCurrentVersionAndLockState() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(lock.revisionId))
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.lockHolderSubject").value("editor-1"));
    }

    @Test
    void reviewerRoleCanReadRevisionButNotAcquireLock() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());
    }

    @Test
    void gettingNonExistentRevisionReturns404() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get(
                        "/api/v1/map-revisions/{revisionId}",
                        "11111111-1111-1111-1111-111111111111")
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REVISION_NOT_FOUND"));
    }
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: 新增 3 个用例中前两个已经能通过部分断言但整体因为端点未实现返回 404 冲突预期值而 FAIL,第三个 FAIL(GET 端点不存在)。

- [ ] **Step 3: 在 `RevisionService.java` 追加 `getRevisionOrThrow` 与实体→契约模型转换**

在 `submitOperations` 方法之后插入:

```java
    /** 按 ID 读取草稿详情,不存在抛 404 REVISION_NOT_FOUND。 */
    public com.hdmapstudio.studioapi.contracts.MapRevision getRevisionOrThrow(UUID revisionId) {
        return toApiModel(getRevisionEntityOrThrow(revisionId));
    }

    /** 实体 → contracts MapRevision 模型。lockExpiresAt 为 null 时保持 null,不做兜底值。 */
    private com.hdmapstudio.studioapi.contracts.MapRevision toApiModel(MapRevisionEntity entity) {
        var model = new com.hdmapstudio.studioapi.contracts.MapRevision();
        model.setId(entity.getId());
        model.setSessionId(entity.getSessionId());
        model.setVersion(entity.getVersion());
        model.setLockHolderSubject(entity.getLockHolderSubject());
        model.setLockExpiresAt(
                entity.getLockExpiresAt() == null
                        ? null
                        : entity.getLockExpiresAt().atOffset(ZoneOffset.UTC));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        model.setUpdatedAt(entity.getUpdatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
```

- [ ] **Step 4: 在 `RevisionController.java` 追加读取端点**

在 `submitOperations` 方法之后插入:

```java
    /** 读取草稿详情。 */
    @GetMapping("/map-revisions/{revisionId}")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public com.hdmapstudio.studioapi.contracts.MapRevision getRevision(
            @PathVariable UUID revisionId) {
        return revisionService.getRevisionOrThrow(revisionId);
    }
```

新增 import:
```java
import org.springframework.web.bind.annotation.GetMapping;
```

- [ ] **Step 5: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(18 tests)。

- [ ] **Step 6: 运行 studio-api 全量测试与 contracts/bootstrap 确认无回归**

Run:
```bash
mvn -q -f services/studio-api/pom.xml test
pnpm run bootstrap
```
Expected: 两条命令都成功退出。

- [ ] **Step 7: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/revision/RevisionController.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/revision/RevisionApiIntegrationTest.java
git commit -m "feat(studio-api): RevisionModule 读取草稿端点,M1-1 收尾"
```

---

## M1-1 完成后交给 M1-2/M1-4 的契约

- `RevisionService` 的四个公开方法是唯一入口:`acquireOrRenewLock(sessionId, actorSubject)`、`releaseLock(revisionId, lockToken)`、`submitOperations(revisionId, lockToken, expectedVersion, actorSubject, operations)`、`getRevisionOrThrow(revisionId)`。M1-2 的 `FeatureModule` 直接注入 `RevisionService` 调用 `submitOperations` 完成锁/版本校验,不重新实现这套逻辑,也不直接访问 `MapRevisionRepository`/`EditOperationRepository`。
- 错误码 `LOCK_CONFLICT`(409)与 `REVISION_CONFLICT`(409)语义不同,前端(M1-4)必须分别处理:前者提示"锁被占用/已过期,请重新获取",后者提示"版本落后,需要拉取最新状态后 rebase"。
- `X-Lock-Token` 请求头是 `DELETE .../lock` 与 `POST .../operations` 的必填凭证,取自 `AcquireLockResponse.lockToken`。
- `edit_operation.type`/`payload` 的具体取值由 M1-2 定义;`payload` 在契约层是自由格式对象(`Map<String,Object>`),服务端存储前会整体序列化成字符串,M1-1 不提供任何解析/回读单条操作的接口。
- 编辑锁 TTL 硬编码在 `RevisionService.LOCK_TTL`(45 秒);M1-4 前端心跳续期间隔建议 15 秒,不在本仓库任何配置项里,是前端自己的定时器参数。
