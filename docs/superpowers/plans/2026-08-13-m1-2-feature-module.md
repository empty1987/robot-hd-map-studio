# M1-2: 语义对象后端(FeatureModule) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 `FeatureModule`:蓝图 4.2 节五类语义对象(通道/区域/任务点/停靠点/设施)与关系(连通/归属/规则/任务关联)的批次提交(结构性校验、软删除、幂等)与查询,完全复用已合并的 `RevisionModule` 做锁/版本控制,不修改其任何代码。

**Architecture:** 单表多态 `semantic_feature`(feature_type 判别列 + GeoJSON `TEXT` 几何 + 自由格式 `TEXT` properties)+ `feature_relation`。`FeatureController` 新增独立端点,内部 `@Transactional` 方法先调用 `RevisionService.submitOperations(...)` 完成锁/版本校验与审计日志,成功后在同一个事务里把每条操作的 `payload` 解析、结构性校验、写入 `semantic_feature`/`feature_relation`。只做结构性完整性校验(必填属性齐全、几何形状合法、引用对象存在未删除),不做跨对象空间/拓扑质量校验(留给 M2 `ValidationModule`)。

**Tech Stack:** 延续 M0/M1-1 基线:Spring Boot 3 / Java 21、PostgreSQL 16(Spring Data JDBC,非 JPA)、Flyway、JWT 鉴权、openapi-typescript(TS 契约生成)、openapi-generator-maven-plugin(Java 契约生成)。

## Global Constraints

- `FeatureModule` 绝不做跨对象空间/拓扑质量校验(自交、断连、方向兼容、地面置信度、最小长度等);只做结构性完整性校验。
- `FeatureModule` 绝不直接访问 `MapRevisionRepository`/`EditOperationRepository`;只通过 `RevisionService` 的四个公开方法与 `RevisionModule` 交互,不修改其任何代码。
- `semantic_feature.id`/`feature_relation.id` 由客户端在 payload 中提供,不由数据库生成。
- 软删除:`DELETE_FEATURE`/`DELETE_RELATION` 写 `deleted_at`,不做物理删除;所有查询默认过滤已软删除的记录。`DELETE_FEATURE` 必须级联软删除引用它的存活关系。
- 每条编辑操作在同一个数据库事务里完成"RevisionModule 日志写入 + FeatureModule 状态写入";`FeatureService` 的写方法调用 `RevisionService.submitOperations(...)`(两者都是默认 `REQUIRED` 传播级别的 `@Transactional`,跨 bean 调用天然共享同一事务,不是同一个类内部自调用,不存在 Spring AOP 代理自调用失效的问题)。
- **`FeatureModule` 不需要给 `semantic_feature`/`feature_relation` 加任何 `FOR UPDATE` 行锁。** `RevisionService.submitOperations` 已经对 `map_revision` 行加锁并持有到事务提交,同一 `revisionId` 下并发的两个 `feature-operations` 请求会在第一步就被这把锁串行化,`FeatureService` 后续对 `semantic_feature`/`feature_relation` 的写入天然不会并发冲突。不要重新发明这套机制。
- 创建操作(`CREATE_FEATURE`/`CREATE_RELATION`)必须区分"同一 `operationId` 重试"(静默成功)与"不同 `operationId` 复用同一 id"(409 `FEATURE_CONFLICT`),依据各自表上的 `created_by_operation_id` 列判定。
- `UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION`/`DELETE_RELATION` 引用的对象必须在**同一 `revisionId`** 下存在且未软删除,否则 400 `FEATURE_VALIDATION_ERROR`,不允许跨草稿引用。
- 批次内操作按提交顺序依次处理(不重排、不并发处理),这样"同一批里先建两个对象、再建它们之间的关系"才能生效。
- 批次内任一操作校验失败,整批(含已经处理过的其它操作)通过异常传播触发事务回滚,零写入——不需要额外的"先校验全部、再统一写入"两阶段设计,单个 `@Transactional` 方法内异常传播即可保证原子性。
- 几何存 GeoJSON `TEXT`,不引入 PostGIS geometry 列或 JTS 依赖。
- 先扩展 contracts,再实现后端(既有模式)。

---

## 文件结构总览

```text
packages/contracts/
├── openapi/studio-api.yaml                    # 新增 schema/路径/错误码(Modify)
├── src/index.ts                               # 新增类型导出(Modify)
└── src/__typecheck__/feature.typecheck.ts     # 新增(Create)

services/studio-api/
├── src/main/resources/db/migration/
│   └── V3__feature_module.sql                 # 新增(Create)
├── src/main/java/com/hdmapstudio/studioapi/feature/
│   ├── SemanticFeatureEntity.java              # 新增(Create)
│   ├── SemanticFeatureRepository.java          # 新增(Create)
│   ├── FeatureRelationEntity.java              # 新增(Create)
│   ├── FeatureRelationRepository.java          # 新增(Create)
│   ├── FeatureOperationPayloads.java           # 新增:5 个 payload record(Create)
│   ├── FeatureOperationPayloadParser.java      # 新增(Create)
│   ├── FeatureStructuralValidator.java         # 新增(Create)
│   ├── FeatureService.java                     # 新增(Create)
│   └── FeatureController.java                  # 新增(Create)
├── src/test/java/com/hdmapstudio/studioapi/
│   ├── FlywayMigrationTest.java                # 断言新增两张表(Modify)
│   ├── contracts/GeneratedContractsSmokeTest.java  # 新增断言(Modify)
│   └── feature/
│       ├── FeatureOperationPayloadParserTest.java  # 新增,纯单元测试(Create)
│       ├── FeatureStructuralValidatorTest.java     # 新增,纯单元测试(Create)
│       └── FeatureApiIntegrationTest.java          # 新增,集成测试(Create)
```

---

### Task 1: Contracts 扩展

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Modify: `packages/contracts/src/index.ts`
- Create: `packages/contracts/src/__typecheck__/feature.typecheck.ts`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`

**Interfaces:**
- Produces: TS 类型 `SemanticFeature`/`FeatureRelation`(供 Task 4-6 及未来前端使用);Java 生成类 `com.hdmapstudio.studioapi.contracts.{SemanticFeature,FeatureRelation}`(供 Task 4-6 使用);`ErrorCode` 新增 `FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT`。**不新增**请求/响应包装类型——批次提交端点直接复用 M1-1 已有的 `SubmitOperationsRequest`/`SubmitOperationsResponse`/`EditOperationInput`。

- [ ] **Step 1: 在 `packages/contracts/openapi/studio-api.yaml` 的 `ErrorCode` 枚举中新增两个错误码**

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
        - REVISION_NOT_FOUND
        - LOCK_CONFLICT
        - REVISION_CONFLICT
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
        - FEATURE_VALIDATION_ERROR
        - FEATURE_CONFLICT
        - VALIDATION_ERROR
        - INTERNAL_ERROR
```

- [ ] **Step 2: 在 `paths` 里新增三个路径,紧跟在 `/map-revisions/{revisionId}/operations` 之后、`/map-projects` 之前**

找到(`/map-revisions/{revisionId}/operations` 路径块的结尾,即 `"409": $ref: "#/components/responses/Conflict"` 那一行,后面紧跟空行和 `/map-projects:`):
```yaml
        "409":
          $ref: "#/components/responses/Conflict"

  /map-projects:
```

改为:
```yaml
        "409":
          $ref: "#/components/responses/Conflict"

  /map-revisions/{revisionId}/feature-operations:
    post:
      operationId: submitFeatureOperations
      summary: 幂等提交一批语义对象/关系编辑操作,整批原子应用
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

  /map-revisions/{revisionId}/features:
    get:
      operationId: listSemanticFeatures
      summary: 列出草稿下全部存活语义对象
      security:
        - bearerAuth:
            [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/RevisionId"
      responses:
        "200":
          description: 语义对象列表
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: "#/components/schemas/SemanticFeature"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-revisions/{revisionId}/relations:
    get:
      operationId: listFeatureRelations
      summary: 列出草稿下全部存活对象关系
      security:
        - bearerAuth:
            [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - $ref: "#/components/parameters/RevisionId"
      responses:
        "200":
          description: 关系列表
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: "#/components/schemas/FeatureRelation"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-projects:
```

- [ ] **Step 3: 在文件末尾(`SubmitOperationsResponse` schema 之后)追加两个新 schema**

找到文件末尾:
```yaml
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

在其后追加:
```yaml

    SemanticFeature:
      type: object
      required: [id, revisionId, featureType, geometry, properties, createdAt, updatedAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        revisionId:
          type: string
          format: uuid
          readOnly: true
        featureType:
          type: string
          description: "CHANNEL / ZONE / WAYPOINT / DOCK / FACILITY"
        geometry:
          type: object
          additionalProperties: true
          description: GeoJSON Geometry(LineString/Polygon/Point,坐标含 Z)
        properties:
          type: object
          additionalProperties: true
          description: 按 featureType 有不同必填键,见蓝图 4.2
        createdAt:
          type: string
          format: date-time
          readOnly: true
        updatedAt:
          type: string
          format: date-time
          readOnly: true

    FeatureRelation:
      type: object
      required: [id, revisionId, relationType, fromFeatureId, toFeatureId, createdAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        revisionId:
          type: string
          format: uuid
          readOnly: true
        relationType:
          type: string
          description: "CONNECTS / BELONGS_TO / APPLIES_RULE / ASSOCIATED_TASK"
        fromFeatureId:
          type: string
          format: uuid
        toFeatureId:
          type: string
          format: uuid
        createdAt:
          type: string
          format: date-time
          readOnly: true
```

- [ ] **Step 4: 更新 `packages/contracts/src/index.ts` 新增类型导出**

在文件末尾追加:
```typescript
export type SemanticFeature = components["schemas"]["SemanticFeature"];
export type FeatureRelation = components["schemas"]["FeatureRelation"];
```

- [ ] **Step 5: 创建 `packages/contracts/src/__typecheck__/feature.typecheck.ts`**

```typescript
import type {
  EditOperationInput,
  FeatureRelation,
  SemanticFeature,
  SubmitOperationsRequest,
} from "../index.js";

// 断言 1:SemanticFeature 的 geometry/properties 是自由格式对象,
// FeatureModule 只做结构性校验,不在契约层限定具体子类型的字段形状。
const sampleFeature: SemanticFeature = {
  id: "11111111-1111-1111-1111-111111111111",
  revisionId: "22222222-2222-2222-2222-222222222222",
  featureType: "CHANNEL",
  geometry: {
    type: "LineString",
    coordinates: [
      [0, 0, 0],
      [10, 0, 0],
    ],
  },
  properties: {
    direction: "BIDIRECTIONAL",
    widthMeters: 2.5,
    speedLimitKph: 5,
    enabled: true,
  },
  createdAt: "2026-08-13T00:00:00Z",
  updatedAt: "2026-08-13T00:00:00Z",
};

// 断言 2:FeatureRelation 携带 fromFeatureId/toFeatureId,关系本身不描述几何。
const sampleRelation: FeatureRelation = {
  id: "33333333-3333-3333-3333-333333333333",
  revisionId: sampleFeature.revisionId,
  relationType: "CONNECTS",
  fromFeatureId: sampleFeature.id,
  toFeatureId: "44444444-4444-4444-4444-444444444444",
  createdAt: "2026-08-13T00:00:00Z",
};

// 断言 3:批次提交复用 M1-1 已有的 SubmitOperationsRequest/EditOperationInput,
// 不需要 FeatureModule 自己的包装类型——type 取本模块定义的 5 种值之一,
// payload 是自由格式对象。
const createFeatureOp: EditOperationInput = {
  operationId: "55555555-5555-5555-5555-555555555555",
  type: "CREATE_FEATURE",
  payload: {
    featureId: sampleFeature.id,
    featureType: "CHANNEL",
    geometry: sampleFeature.geometry,
    properties: sampleFeature.properties,
  },
};
const sampleRequest: SubmitOperationsRequest = {
  expectedVersion: 0,
  operations: [createFeatureOp],
};

void sampleFeature;
void sampleRelation;
void sampleRequest;
```

- [ ] **Step 6: 运行 TS 契约生成与类型检查**

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: 无错误退出。

- [ ] **Step 7: 在 `GeneratedContractsSmokeTest.java` 追加断言,验证 Java 端生成的模型形状**

找到文件末尾:
```java
        assertThat(revision.getVersion()).isEqualTo(0L);
        assertThat(lockResponse.getVersion()).isEqualTo(0L);
        assertThat(operation.getPayload()).containsEntry("k", "v");
    }
}
```

改为(在 `mapRevisionCarriesVersionForOptimisticConcurrency` 方法的闭合 `}` 之后、类的闭合 `}` 之前插入新测试方法):
```java
        assertThat(revision.getVersion()).isEqualTo(0L);
        assertThat(lockResponse.getVersion()).isEqualTo(0L);
        assertThat(operation.getPayload()).containsEntry("k", "v");
    }

    @Test
    void semanticFeatureAndFeatureRelationCarryFreeFormGeometryAndProperties() {
        // geometry/properties 生成为 Map<String, Object>,与 EditOperationInput.payload
        // 同一种 openapi-generator 自由格式对象映射方式——FeatureModule 在 Java 代码里
        // 做结构性校验,契约层不限定具体子类型的字段形状。
        SemanticFeature feature = new SemanticFeature();
        feature.setFeatureType("CHANNEL");
        feature.setGeometry(java.util.Map.of("type", "LineString"));
        feature.setProperties(java.util.Map.of("widthMeters", 2.5));

        FeatureRelation relation = new FeatureRelation();
        relation.setRelationType("CONNECTS");
        relation.setFromFeatureId(java.util.UUID.randomUUID());
        relation.setToFeatureId(java.util.UUID.randomUUID());

        assertThat(feature.getGeometry()).containsEntry("type", "LineString");
        assertThat(feature.getProperties()).containsEntry("widthMeters", 2.5);
        assertThat(relation.getFromFeatureId()).isNotEqualTo(relation.getToFeatureId());
    }
}
```

在文件顶部的 import 区新增(与现有 import 合并,按字母序插入):
```java
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
```

- [ ] **Step 8: 运行 Java 契约生成与冒烟测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=GeneratedContractsSmokeTest -DfailIfNoTests=false`
Expected: 4 tests(含新增的一个), 0 failures。

- [ ] **Step 9: Commit**

```bash
git add packages/contracts/openapi/studio-api.yaml packages/contracts/src/index.ts \
  packages/contracts/src/__typecheck__/feature.typecheck.ts \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java
git commit -m "feat(contracts): M1-2 语义对象 schema(SemanticFeature/FeatureRelation)"
```

---

### Task 2: Flyway 迁移 —— semantic_feature / feature_relation 表

**Files:**
- Create: `services/studio-api/src/main/resources/db/migration/V3__feature_module.sql`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`

**Interfaces:**
- Produces: 数据库表 `semantic_feature`(id/revision_id/feature_type/geometry/properties/created_by_operation_id/created_at/updated_at/deleted_at)、`feature_relation`(id/revision_id/relation_type/from_feature_id/to_feature_id/created_by_operation_id/created_at/deleted_at)——Task 4 的 Entity/Repository 直接映射这两张表。

- [ ] **Step 1: 在 `FlywayMigrationTest.java` 的断言里新增两张表名(RED)**

找到:
```java
            assertThat(tableNames)
                    .contains(
                            "map_project",
                            "map_session",
                            "point_cloud_asset",
                            "map_revision",
                            "edit_operation");
```

改为:
```java
            assertThat(tableNames)
                    .contains(
                            "map_project",
                            "map_session",
                            "point_cloud_asset",
                            "map_revision",
                            "edit_operation",
                            "semantic_feature",
                            "feature_relation");
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest -DfailIfNoTests=false`
Expected: FAIL(实际表集合里没有 `semantic_feature`/`feature_relation`)。

- [ ] **Step 3: 创建迁移文件 `V3__feature_module.sql`**

```sql
-- semantic_feature:单表多态,覆盖蓝图 4.2 五类语义对象(通道/区域/任务点/停靠点/设施)。
-- feature_type 是一级判别列;每类对象内部的具体子类型(如 zoneType=禁行区/限速区)
-- 放在 properties JSON 里,不再拆分二级判别列——子类型枚举值的增减只影响 Java 校验器,
-- 不动 schema。
--
-- geometry/properties 用 TEXT 存 GeoJSON/自由格式 JSON,不用 PostGIS geometry 列或
-- JSONB——与 edit_operation.payload 同一思路,M1-2 不需要真正的空间查询能力
-- (ST_Intersects 等属于 M2 ValidationModule 的需求)。
CREATE TABLE semantic_feature (
    id UUID PRIMARY KEY,                    -- 客户端生成(创建操作的 featureId)
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    feature_type TEXT NOT NULL,             -- CHANNEL / ZONE / WAYPOINT / DOCK / FACILITY
    geometry TEXT NOT NULL,
    properties TEXT NOT NULL,
    -- 创建该行的 operationId,仅用于区分 CREATE_FEATURE 的"真重试"
    -- (同一 operationId 再次提交,静默成功)与"ID 冲突"(不同 operationId
    -- 复用同一 featureId,拒绝)——不是通用审计字段,完整审计轨迹在 edit_operation。
    created_by_operation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ                  -- 软删除标记,NULL 表示存活
);

CREATE INDEX idx_semantic_feature_revision_alive
    ON semantic_feature (revision_id)
    WHERE deleted_at IS NULL;

-- feature_relation:关系域(连通/归属/规则/任务关联)。
CREATE TABLE feature_relation (
    id UUID PRIMARY KEY,                    -- 客户端生成(relationId)
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    relation_type TEXT NOT NULL,            -- CONNECTS / BELONGS_TO / APPLIES_RULE / ASSOCIATED_TASK
    from_feature_id UUID NOT NULL REFERENCES semantic_feature (id),
    to_feature_id UUID NOT NULL REFERENCES semantic_feature (id),
    created_by_operation_id UUID NOT NULL,  -- 同上,仅用于 CREATE_RELATION 的重试/冲突判定
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);

CREATE INDEX idx_feature_relation_revision_alive
    ON feature_relation (revision_id)
    WHERE deleted_at IS NULL;

-- 支撑 DELETE_FEATURE 级联软删除时查找引用该对象的存活关系。
CREATE INDEX idx_feature_relation_from_feature ON feature_relation (from_feature_id);
CREATE INDEX idx_feature_relation_to_feature ON feature_relation (to_feature_id);
```

- [ ] **Step 4: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest -DfailIfNoTests=false`
Expected: PASS(1 test)。

- [ ] **Step 5: Commit**

```bash
git add services/studio-api/src/main/resources/db/migration/V3__feature_module.sql \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
git commit -m "feat(studio-api): V3 迁移新增 semantic_feature/feature_relation 表"
```

---

### Task 3: 操作 payload 解析与结构性校验器(纯函数,无 Spring 依赖)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloads.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloadParser.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureStructuralValidator.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloadParserTest.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureStructuralValidatorTest.java`

**Interfaces:**
- Consumes: `com.hdmapstudio.studioapi.common.ApiException`、`com.hdmapstudio.studioapi.contracts.ErrorCode`(已存在)
- Produces: `FeatureOperationPayloadParser.parseCreateFeature/parseUpdateFeature/parseDeleteFeature/parseCreateRelation/parseDeleteRelation(Map<String,Object> payload)` 五个静态方法,返回对应的 record;`FeatureStructuralValidator.validate(String featureType, Map<String,Object> geometry, Map<String,Object> properties)` 静态方法——Task 5 的 `FeatureService` 直接调用这两个类,不重新实现解析/校验逻辑。这些类不依赖数据库、不依赖 Spring 容器,本任务的测试全部是纯 JUnit 单元测试(无 `@SpringBootTest`,无 Testcontainers,运行速度快)。

- [ ] **Step 1: 写失败测试(RED)`FeatureOperationPayloadParserTest.java`**

```java
package com.hdmapstudio.studioapi.feature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.common.ApiException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FeatureOperationPayloadParserTest {

    @Test
    void parseCreateFeatureExtractsAllFields() {
        UUID featureId = UUID.randomUUID();
        Map<String, Object> geometry = Map.of("type", "Point", "coordinates", java.util.List.of(1, 2, 3));
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT");
        Map<String, Object> payload = Map.of(
                "featureId", featureId.toString(),
                "featureType", "WAYPOINT",
                "geometry", geometry,
                "properties", properties);

        var parsed = FeatureOperationPayloadParser.parseCreateFeature(payload);

        assertThat(parsed.featureId()).isEqualTo(featureId);
        assertThat(parsed.featureType()).isEqualTo("WAYPOINT");
        assertThat(parsed.geometry()).isEqualTo(geometry);
        assertThat(parsed.properties()).isEqualTo(properties);
    }

    @Test
    void parseCreateFeatureRejectsMissingFeatureId() {
        Map<String, Object> payload = Map.of(
                "featureType", "WAYPOINT",
                "geometry", Map.of("type", "Point"),
                "properties", Map.of());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateFeature(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("featureId");
    }

    @Test
    void parseCreateFeatureRejectsMalformedFeatureId() {
        Map<String, Object> payload = Map.of(
                "featureId", "not-a-uuid",
                "featureType", "WAYPOINT",
                "geometry", Map.of("type", "Point"),
                "properties", Map.of());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateFeature(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("featureId");
    }

    @Test
    void parseUpdateFeatureExtractsFeatureIdGeometryProperties() {
        UUID featureId = UUID.randomUUID();
        Map<String, Object> geometry = Map.of("type", "Point", "coordinates", java.util.List.of(1, 2, 3));
        Map<String, Object> properties = Map.of("label", "gate-1");
        Map<String, Object> payload = Map.of(
                "featureId", featureId.toString(), "geometry", geometry, "properties", properties);

        var parsed = FeatureOperationPayloadParser.parseUpdateFeature(payload);

        assertThat(parsed.featureId()).isEqualTo(featureId);
        assertThat(parsed.geometry()).isEqualTo(geometry);
        assertThat(parsed.properties()).isEqualTo(properties);
    }

    @Test
    void parseDeleteFeatureExtractsFeatureId() {
        UUID featureId = UUID.randomUUID();
        var parsed = FeatureOperationPayloadParser.parseDeleteFeature(
                Map.of("featureId", featureId.toString()));

        assertThat(parsed.featureId()).isEqualTo(featureId);
    }

    @Test
    void parseCreateRelationExtractsAllFieldsAndValidatesRelationType() {
        UUID relationId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        Map<String, Object> payload = Map.of(
                "relationId", relationId.toString(),
                "relationType", "CONNECTS",
                "fromFeatureId", from.toString(),
                "toFeatureId", to.toString());

        var parsed = FeatureOperationPayloadParser.parseCreateRelation(payload);

        assertThat(parsed.relationId()).isEqualTo(relationId);
        assertThat(parsed.relationType()).isEqualTo("CONNECTS");
        assertThat(parsed.fromFeatureId()).isEqualTo(from);
        assertThat(parsed.toFeatureId()).isEqualTo(to);
    }

    @Test
    void parseCreateRelationRejectsUnknownRelationType() {
        Map<String, Object> payload = Map.of(
                "relationId", UUID.randomUUID().toString(),
                "relationType", "TELEPORTS_TO",
                "fromFeatureId", UUID.randomUUID().toString(),
                "toFeatureId", UUID.randomUUID().toString());

        assertThatThrownBy(() -> FeatureOperationPayloadParser.parseCreateRelation(payload))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("relationType");
    }

    @Test
    void parseDeleteRelationExtractsRelationId() {
        UUID relationId = UUID.randomUUID();
        var parsed = FeatureOperationPayloadParser.parseDeleteRelation(
                Map.of("relationId", relationId.toString()));

        assertThat(parsed.relationId()).isEqualTo(relationId);
    }
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureOperationPayloadParserTest -DfailIfNoTests=false`
Expected: 编译失败(类还不存在)。

- [ ] **Step 3: 创建 `FeatureOperationPayloads.java`(5 个 payload record)**

```java
package com.hdmapstudio.studioapi.feature;

import java.util.Map;
import java.util.UUID;

/**
 * FeatureModule 五种操作类型对应的已解析 payload 形状(M1-2)。
 *
 * <p>由 {@link FeatureOperationPayloadParser} 从 {@code EditOperationInput.payload}
 * (自由格式 {@code Map<String,Object>})解析而来,只做"字段是否存在、类型是否对"的
 * 结构性检查,不做几何/属性的深层校验(那是 {@link FeatureStructuralValidator} 的职责)。
 */
final class FeatureOperationPayloads {

    private FeatureOperationPayloads() {}

    record CreateFeature(
            UUID featureId, String featureType, Map<String, Object> geometry, Map<String, Object> properties) {}

    record UpdateFeature(UUID featureId, Map<String, Object> geometry, Map<String, Object> properties) {}

    record DeleteFeature(UUID featureId) {}

    record CreateRelation(UUID relationId, String relationType, UUID fromFeatureId, UUID toFeatureId) {}

    record DeleteRelation(UUID relationId) {}
}
```

- [ ] **Step 4: 创建 `FeatureOperationPayloadParser.java`**

```java
package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.UpdateFeature;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * 把 {@code EditOperationInput.payload}(自由格式 {@code Map<String,Object>})解析成
 * FeatureModule 五种操作类型各自的强类型 record(M1-2)。
 *
 * <p>只做结构性检查(字段存在、UUID 格式合法、`relationType` 是已知枚举值);
 * 不校验几何形状或对象是否真实存在——前者是 {@link FeatureStructuralValidator} 的职责,
 * 后者需要查数据库,是 {@code FeatureService} 的职责。
 */
final class FeatureOperationPayloadParser {

    static final Set<String> KNOWN_RELATION_TYPES =
            Set.of("CONNECTS", "BELONGS_TO", "APPLIES_RULE", "ASSOCIATED_TASK");

    private FeatureOperationPayloadParser() {}

    static CreateFeature parseCreateFeature(Map<String, Object> payload) {
        return new CreateFeature(
                requireUuid(payload, "featureId"),
                requireString(payload, "featureType"),
                requireObject(payload, "geometry"),
                requireObject(payload, "properties"));
    }

    static UpdateFeature parseUpdateFeature(Map<String, Object> payload) {
        return new UpdateFeature(
                requireUuid(payload, "featureId"),
                requireObject(payload, "geometry"),
                requireObject(payload, "properties"));
    }

    static DeleteFeature parseDeleteFeature(Map<String, Object> payload) {
        return new DeleteFeature(requireUuid(payload, "featureId"));
    }

    static CreateRelation parseCreateRelation(Map<String, Object> payload) {
        String relationType = requireString(payload, "relationType");
        if (!KNOWN_RELATION_TYPES.contains(relationType)) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "未知的 relationType: " + relationType);
        }
        return new CreateRelation(
                requireUuid(payload, "relationId"),
                relationType,
                requireUuid(payload, "fromFeatureId"),
                requireUuid(payload, "toFeatureId"));
    }

    static DeleteRelation parseDeleteRelation(Map<String, Object> payload) {
        return new DeleteRelation(requireUuid(payload, "relationId"));
    }

    private static UUID requireUuid(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof String s)) {
            throw missingField(key);
        }
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "payload." + key + " 不是合法的 UUID: " + s);
        }
    }

    private static String requireString(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof String s) || s.isBlank()) {
            throw missingField(key);
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof Map)) {
            throw missingField(key);
        }
        return (Map<String, Object>) raw;
    }

    private static ApiException missingField(String key) {
        return new ApiException(
                ErrorCode.FEATURE_VALIDATION_ERROR,
                HttpStatus.BAD_REQUEST,
                "payload 缺少必填字段或字段类型不对: " + key);
    }
}
```

- [ ] **Step 5: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureOperationPayloadParserTest -DfailIfNoTests=false`
Expected: PASS(8 tests)。

- [ ] **Step 6: 写失败测试(RED)`FeatureStructuralValidatorTest.java`**

```java
package com.hdmapstudio.studioapi.feature;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.common.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeatureStructuralValidatorTest {

    private static Map<String, Object> lineString(Object... points) {
        return Map.of("type", "LineString", "coordinates", List.of(points));
    }

    private static Map<String, Object> polygon(List<?> ring) {
        return Map.of("type", "Polygon", "coordinates", List.of(ring));
    }

    private static Map<String, Object> point(double x, double y, double z) {
        return Map.of("type", "Point", "coordinates", List.of(x, y, z));
    }

    @Test
    void channelWithValidLineStringAndAllRequiredPropertiesPasses() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(10, 0, 0));
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatCode(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void channelMissingWidthMetersFailsWithMissingPropertiesDetail() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(10, 0, 0));
        Map<String, Object> properties = Map.of("direction", "BIDIRECTIONAL", "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiException = (ApiException) e;
                    @SuppressWarnings("unchecked")
                    List<String> missing =
                            (List<String>) apiException.getDetails().get("missingProperties");
                    org.assertj.core.api.Assertions.assertThat(missing).contains("widthMeters");
                });
    }

    @Test
    void channelWithPointGeometryInsteadOfLineStringFails() {
        Map<String, Object> geometry = point(0, 0, 0);
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("LineString");
    }

    @Test
    void channelWithSinglePointLineStringFails() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0));
        Map<String, Object> properties =
                Map.of("direction", "BIDIRECTIONAL", "widthMeters", 2.5, "speedLimitKph", 5, "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("CHANNEL", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("2");
    }

    @Test
    void zoneWithClosedPolygonAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = polygon(
                List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(10, 10, 0), List.of(0, 0, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatCode(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void zoneWithUnclosedPolygonFails() {
        Map<String, Object> geometry = polygon(
                List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(10, 10, 0), List.of(1, 1, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("闭合");
    }

    @Test
    void zoneWithFewerThanFourRingPointsFails() {
        Map<String, Object> geometry =
                polygon(List.of(List.of(0, 0, 0), List.of(10, 0, 0), List.of(0, 0, 0)));
        Map<String, Object> properties = Map.of("zoneType", "NO_ENTRY", "enabled", true);

        assertThatThrownBy(() -> FeatureStructuralValidator.validate("ZONE", geometry, properties))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void waypointWithValidPointAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = point(1, 2, 0.5);
        Map<String, Object> properties = Map.of("taskType", "PATROL_POINT", "label", "gate-1", "headingDeg", 90);

        assertThatCode(() -> FeatureStructuralValidator.validate("WAYPOINT", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void dockWithValidPointAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = point(1, 2, 0.5);
        Map<String, Object> properties =
                Map.of("dockType", "CHARGING", "headingDeg", 180, "clearanceMeters", 1.5);

        assertThatCode(() -> FeatureStructuralValidator.validate("DOCK", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void facilityWithValidLineStringAndRequiredPropertiesPasses() {
        Map<String, Object> geometry = lineString(List.of(0, 0, 0), List.of(2, 0, 0));
        Map<String, Object> properties = Map.of("facilityType", "STOP_LINE", "riskLevel", "LOW");

        assertThatCode(() -> FeatureStructuralValidator.validate("FACILITY", geometry, properties))
                .doesNotThrowAnyException();
    }

    @Test
    void unknownFeatureTypeFails() {
        Map<String, Object> geometry = point(0, 0, 0);
        assertThatThrownBy(() -> FeatureStructuralValidator.validate("SPACESHIP", geometry, Map.of()))
                .isInstanceOf(ApiException.class);
    }
}
```

- [ ] **Step 7: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureStructuralValidatorTest -DfailIfNoTests=false`
Expected: 编译失败(类还不存在)。

- [ ] **Step 8: 创建 `FeatureStructuralValidator.java`**

```java
package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 语义对象结构性校验(M1-2)。
 *
 * <p>只校验"这个对象的形状是否合法"(必填属性齐全、几何类型/点数符合蓝图 4.2 的
 * 最低结构要求),不校验"这个对象的质量是否达标"(自交、断连、方向兼容、地面
 * 置信度、最小长度等)——后者是 M2 {@code ValidationModule} 的职责,需要跨对象
 * 空间计算能力,本类完全不涉及。
 *
 * <p>Polygon 只校验外环(`coordinates[0]`):首尾坐标相同、点数 ≥ 4。不校验内环
 * (洞),蓝图 4.2 的区域对象不需要洞,YAGNI。
 */
final class FeatureStructuralValidator {

    private static final Map<String, List<String>> REQUIRED_PROPERTIES =
            Map.of(
                    "CHANNEL", List.of("direction", "widthMeters", "speedLimitKph", "enabled"),
                    "ZONE", List.of("zoneType", "enabled"),
                    "WAYPOINT", List.of("taskType", "label", "headingDeg"),
                    "DOCK", List.of("dockType", "headingDeg", "clearanceMeters"),
                    "FACILITY", List.of("facilityType", "riskLevel"));

    private static final Map<String, String> EXPECTED_GEOMETRY_TYPE =
            Map.of(
                    "CHANNEL", "LineString",
                    "ZONE", "Polygon",
                    "WAYPOINT", "Point",
                    "DOCK", "Point",
                    "FACILITY", "LineString");

    private FeatureStructuralValidator() {}

    static void validate(String featureType, Map<String, Object> geometry, Map<String, Object> properties) {
        List<String> requiredProps = REQUIRED_PROPERTIES.get(featureType);
        if (requiredProps == null) {
            throw validationError("未知的 featureType: " + featureType);
        }
        validateProperties(requiredProps, properties);
        validateGeometry(featureType, geometry);
    }

    private static void validateProperties(List<String> required, Map<String, Object> properties) {
        List<String> missing = required.stream().filter(key -> !properties.containsKey(key)).toList();
        if (!missing.isEmpty()) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "缺少必填属性: " + String.join(",", missing),
                    Map.of("missingProperties", missing));
        }
    }

    private static void validateGeometry(String featureType, Map<String, Object> geometry) {
        String expectedType = EXPECTED_GEOMETRY_TYPE.get(featureType);
        Object actualType = geometry.get("type");
        if (!expectedType.equals(actualType)) {
            throw validationError(
                    featureType + " 要求几何类型 " + expectedType + ",实际是 " + actualType);
        }

        Object rawCoordinates = geometry.get("coordinates");
        if (!(rawCoordinates instanceof List<?> coordinates)) {
            throw validationError("geometry.coordinates 缺失或格式不对");
        }

        switch (expectedType) {
            case "Point" -> validatePoint(coordinates);
            case "LineString" -> validateLineString(coordinates);
            case "Polygon" -> validatePolygon(coordinates);
            default -> throw validationError("不支持的几何类型: " + expectedType);
        }
    }

    /** Point.coordinates 直接是 [x,y,z],不是坐标数组的数组。 */
    private static void validatePoint(List<?> coordinates) {
        if (coordinates.size() != 3) {
            throw validationError("Point 坐标必须是 [x,y,z] 三元组,实际长度 " + coordinates.size());
        }
    }

    /** LineString.coordinates = [[x,y,z], [x,y,z], ...],至少 2 个点。 */
    private static void validateLineString(List<?> coordinates) {
        if (coordinates.size() < 2) {
            throw validationError("LineString 坐标点数至少为 2,实际 " + coordinates.size());
        }
    }

    /**
     * Polygon.coordinates = [外环, 内环1, 内环2, ...],每个环是 [[x,y,z],...]。
     * 只校验外环(coordinates.get(0)):首尾坐标相同(闭合)、点数 ≥ 4。
     */
    private static void validatePolygon(List<?> coordinates) {
        if (coordinates.isEmpty() || !(coordinates.get(0) instanceof List<?> exteriorRing)) {
            throw validationError("Polygon 缺少外环坐标");
        }
        if (exteriorRing.size() < 4) {
            throw validationError("Polygon 外环坐标点数至少为 4,实际 " + exteriorRing.size());
        }
        Object first = exteriorRing.get(0);
        Object last = exteriorRing.get(exteriorRing.size() - 1);
        if (!first.equals(last)) {
            throw validationError("Polygon 外环必须闭合(首尾坐标相同)");
        }
    }

    private static ApiException validationError(String message) {
        return new ApiException(ErrorCode.FEATURE_VALIDATION_ERROR, HttpStatus.BAD_REQUEST, message);
    }
}
```

- [ ] **Step 9: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureStructuralValidatorTest -DfailIfNoTests=false`
Expected: PASS(11 tests)。

- [ ] **Step 10: 运行本任务全部测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureOperationPayloadParserTest,FeatureStructuralValidatorTest -DfailIfNoTests=false`
Expected: PASS(19 tests)。

- [ ] **Step 11: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloads.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloadParser.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureStructuralValidator.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureOperationPayloadParserTest.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureStructuralValidatorTest.java
git commit -m "feat(studio-api): FeatureModule 操作 payload 解析与结构性校验器(纯函数)"
```

---

### Task 4: Entity 与 Repository(Persistable 模式)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/SemanticFeatureEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/SemanticFeatureRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureRelationEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureRelationRepository.java`

**Interfaces:**
- Produces: `SemanticFeatureRepository`(`findById`/`save`/`findByRevisionIdAndDeletedAtIsNull`)、`FeatureRelationRepository`(`findById`/`save`/`findByRevisionIdAndDeletedAtIsNull`/`findByFromFeatureIdOrToFeatureId`)——Task 5 的 `FeatureService` 直接注入使用。

本任务不写独立测试(实体/仓储是数据映射代码,行为完全由 Task 5 的集成测试覆盖——与 M1-1 `MapRevisionEntity`/`MapRevisionRepository` 的处理方式一致)。

- [ ] **Step 1: 创建 `SemanticFeatureEntity.java`**

```java
package com.hdmapstudio.studioapi.feature;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * semantic_feature 表的实体映射(M1-2 FeatureModule)。
 *
 * <p>主键 id 是客户端生成的 featureId(创建操作携带),不是数据库自增/默认值——
 * 与 M1-1 {@code EditOperationEntity} 同样的原因,必须实现 {@link Persistable}
 * 显式声明新增 vs 更新,否则 Spring Data JDBC 会把首次插入误判成"已存在,应
 * UPDATE",导致数据静默丢失。
 *
 * <p>与 {@code EditOperationEntity}(只追加、从不修改)不同,本实体**会**被更新
 * (`UPDATE_FEATURE`/`DELETE_FEATURE` 都是原地更新已存在的行)——通过仓储
 * {@code findById} 查回来的实例(走 {@link PersistenceCreator} 构造器)
 * {@code isNew()} 为 false,修改字段后 {@code save()} 会正确执行 UPDATE。
 */
@Table("semantic_feature")
public class SemanticFeatureEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String featureType;
    private String geometry;
    private String properties;
    private UUID createdByOperationId;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant deletedAt;

    @Transient private final boolean isNew;

    public SemanticFeatureEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public SemanticFeatureEntity(
            UUID id,
            UUID revisionId,
            String featureType,
            String geometry,
            String properties,
            UUID createdByOperationId,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.featureType = featureType;
        this.geometry = geometry;
        this.properties = properties;
        this.createdByOperationId = createdByOperationId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.deletedAt = deletedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getFeatureType() { return featureType; }
    public void setFeatureType(String featureType) { this.featureType = featureType; }
    public String getGeometry() { return geometry; }
    public void setGeometry(String geometry) { this.geometry = geometry; }
    public String getProperties() { return properties; }
    public void setProperties(String properties) { this.properties = properties; }
    public UUID getCreatedByOperationId() { return createdByOperationId; }
    public void setCreatedByOperationId(UUID createdByOperationId) { this.createdByOperationId = createdByOperationId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
```

- [ ] **Step 2: 创建 `SemanticFeatureRepository.java`**

```java
package com.hdmapstudio.studioapi.feature;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * semantic_feature 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByRevisionIdAndDeletedAtIsNull(UUID)} 供 GET 查询端点与
 * {@code FeatureService} 内部的"引用对象是否存在/未删除"校验共同复用。
 */
public interface SemanticFeatureRepository extends CrudRepository<SemanticFeatureEntity, UUID> {
    List<SemanticFeatureEntity> findByRevisionIdAndDeletedAtIsNull(UUID revisionId);
}
```

- [ ] **Step 3: 创建 `FeatureRelationEntity.java`**

```java
package com.hdmapstudio.studioapi.feature;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * feature_relation 表的实体映射(M1-2 FeatureModule)。
 *
 * <p>与 {@link SemanticFeatureEntity} 同样的 {@link Persistable} 模式:主键
 * relationId 由客户端生成,{@code DELETE_RELATION} 与 {@code DELETE_FEATURE}
 * 级联删除都是原地更新 {@code deletedAt},需要区分新增 vs 更新。
 */
@Table("feature_relation")
public class FeatureRelationEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String relationType;
    private UUID fromFeatureId;
    private UUID toFeatureId;
    private UUID createdByOperationId;
    private Instant createdAt;
    private Instant deletedAt;

    @Transient private final boolean isNew;

    public FeatureRelationEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public FeatureRelationEntity(
            UUID id,
            UUID revisionId,
            String relationType,
            UUID fromFeatureId,
            UUID toFeatureId,
            UUID createdByOperationId,
            Instant createdAt,
            Instant deletedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.relationType = relationType;
        this.fromFeatureId = fromFeatureId;
        this.toFeatureId = toFeatureId;
        this.createdByOperationId = createdByOperationId;
        this.createdAt = createdAt;
        this.deletedAt = deletedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getRelationType() { return relationType; }
    public void setRelationType(String relationType) { this.relationType = relationType; }
    public UUID getFromFeatureId() { return fromFeatureId; }
    public void setFromFeatureId(UUID fromFeatureId) { this.fromFeatureId = fromFeatureId; }
    public UUID getToFeatureId() { return toFeatureId; }
    public void setToFeatureId(UUID toFeatureId) { this.toFeatureId = toFeatureId; }
    public UUID getCreatedByOperationId() { return createdByOperationId; }
    public void setCreatedByOperationId(UUID createdByOperationId) { this.createdByOperationId = createdByOperationId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
```

- [ ] **Step 4: 创建 `FeatureRelationRepository.java`**

```java
package com.hdmapstudio.studioapi.feature;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * feature_relation 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByFromFeatureIdOrToFeatureId(UUID, UUID)} 供 {@code DELETE_FEATURE}
 * 级联软删除时查找所有引用该对象的关系(调用时两个参数传同一个 featureId)。
 */
public interface FeatureRelationRepository extends CrudRepository<FeatureRelationEntity, UUID> {
    List<FeatureRelationEntity> findByRevisionIdAndDeletedAtIsNull(UUID revisionId);

    List<FeatureRelationEntity> findByFromFeatureIdOrToFeatureId(UUID fromFeatureId, UUID toFeatureId);
}
```

- [ ] **Step 5: 编译验证**

Run: `mvn -q -f services/studio-api/pom.xml compile`
Expected: BUILD SUCCESS(新文件与既有代码都能编译通过)。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/SemanticFeatureEntity.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/SemanticFeatureRepository.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureRelationEntity.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureRelationRepository.java
git commit -m "feat(studio-api): FeatureModule Entity/Repository(Persistable 模式)"
```

---

### Task 5: FeatureService 写路径 + FeatureController 写端点

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureController.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureApiIntegrationTest.java`

**Interfaces:**
- Consumes: `RevisionService.submitOperations(revisionId, lockToken, expectedVersion, actorSubject, operations): SubmitOperationsResponse`(M1-1 已有,不修改)、`FeatureOperationPayloadParser`/`FeatureStructuralValidator`(Task 3)、`SemanticFeatureRepository`/`FeatureRelationRepository`(Task 4)
- Produces: `FeatureService.submitFeatureOperations(UUID revisionId, UUID lockToken, long expectedVersion, String actorSubject, List<EditOperationInput> operations): SubmitOperationsResponse`——Task 6 不依赖此方法,但 M1-3/M1-4 前端与未来 `ValidationModule` 会依赖这条写路径产出的 `semantic_feature`/`feature_relation` 当前状态。

- [ ] **Step 1: 写失败测试(RED)`FeatureApiIntegrationTest.java`(先写 CREATE_FEATURE 相关用例)**

```java
package com.hdmapstudio.studioapi.feature;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * FeatureModule 端到端集成测试(M1-2)。
 *
 * <p>覆盖 CLAUDE.md 要求的三类场景:空间几何约束(结构性部分)、软删除、关系完整性,
 * 以及本模块特有的幂等/ID冲突判定、原子性、与 RevisionModule 的锁/版本集成。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class FeatureApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void creatingChannelWithValidPayloadSucceedsAndIsQueryable() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        String featureId = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2.5,
                                                  "speedLimitKph":5,"enabled":true}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(1));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(featureId))
                .andExpect(jsonPath("$[0].featureType").value("CHANNEL"))
                .andExpect(jsonPath("$[0].properties.widthMeters").value(2.5));
    }

    @Test
    void creatingFeatureWithMissingRequiredPropertyReturns400AndAppliesNothing() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","enabled":true}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    /** 测试内部小工具:获取锁并把 revisionId/lockToken 一起返回。 */
    private record AcquiredLock(String revisionId, String lockToken) {}

    private AcquiredLock acquireLock(String sessionId, String editorToken) throws Exception {
        String response = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        var json = objectMapper.readTree(response);
        return new AcquiredLock(json.get("revisionId").asText(), json.get("lockToken").asText());
    }
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest -DfailIfNoTests=false`
Expected: 编译失败或 404(`FeatureController`/`FeatureService` 还不存在)。

- [ ] **Step 3: 创建 `FeatureService.java`**

```java
package com.hdmapstudio.studioapi.feature;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.UpdateFeature;
import com.hdmapstudio.studioapi.revision.RevisionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * FeatureModule 业务服务(M1-2)。
 *
 * <p>{@link #submitFeatureOperations} 先调用 {@link RevisionService#submitOperations}
 * 完成锁/版本校验与 edit_operation 审计日志写入,成功后在**同一个事务**里逐条应用
 * 提交批次里的操作。两个方法都是默认 {@code REQUIRED} 传播级别的 {@code @Transactional},
 * 跨 bean 调用天然共享同一事务——不是同一个类内部自调用,不存在 Spring AOP 代理
 * 自调用失效的问题。
 *
 * <p>不需要给 semantic_feature/feature_relation 加任何 {@code FOR UPDATE} 行锁:
 * {@code RevisionService.submitOperations} 已经对 map_revision 行加锁并持有到事务
 * 提交,同一 revisionId 下并发的两个请求在第一步就被串行化。
 */
@Service
public class FeatureService {

    private final RevisionService revisionService;
    private final SemanticFeatureRepository featureRepository;
    private final FeatureRelationRepository relationRepository;
    private final ObjectMapper objectMapper;

    public FeatureService(
            RevisionService revisionService,
            SemanticFeatureRepository featureRepository,
            FeatureRelationRepository relationRepository,
            ObjectMapper objectMapper) {
        this.revisionService = revisionService;
        this.featureRepository = featureRepository;
        this.relationRepository = relationRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public SubmitOperationsResponse submitFeatureOperations(
            UUID revisionId,
            UUID lockToken,
            long expectedVersion,
            String actorSubject,
            List<EditOperationInput> operations) {
        SubmitOperationsResponse response =
                revisionService.submitOperations(revisionId, lockToken, expectedVersion, actorSubject, operations);

        // 按提交顺序依次处理:同一批里"先建两个对象、再建它们之间的关系"要能生效,
        // 不能重排、不能并发处理。任一操作抛异常都会让本方法的 @Transactional
        // 回滚整个事务(含上面 RevisionModule 已经"写入"的 edit_operation),
        // 不需要额外的两阶段"先校验全部再写入"设计。
        for (EditOperationInput op : operations) {
            applyOperation(revisionId, op);
        }

        return response;
    }

    private void applyOperation(UUID revisionId, EditOperationInput op) {
        switch (op.getType()) {
            case "CREATE_FEATURE" -> applyCreateFeature(
                    revisionId, op.getOperationId(), FeatureOperationPayloadParser.parseCreateFeature(op.getPayload()));
            case "UPDATE_FEATURE" -> applyUpdateFeature(
                    revisionId, FeatureOperationPayloadParser.parseUpdateFeature(op.getPayload()));
            case "DELETE_FEATURE" -> applyDeleteFeature(
                    revisionId, FeatureOperationPayloadParser.parseDeleteFeature(op.getPayload()));
            case "CREATE_RELATION" -> applyCreateRelation(
                    revisionId, op.getOperationId(), FeatureOperationPayloadParser.parseCreateRelation(op.getPayload()));
            case "DELETE_RELATION" -> applyDeleteRelation(
                    revisionId, FeatureOperationPayloadParser.parseDeleteRelation(op.getPayload()));
            default -> throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "未知的操作类型: " + op.getType());
        }
    }

    private void applyCreateFeature(UUID revisionId, UUID operationId, CreateFeature payload) {
        SemanticFeatureEntity existing = featureRepository.findById(payload.featureId()).orElse(null);
        if (existing != null) {
            if (operationId.equals(existing.getCreatedByOperationId())) {
                return; // 真重试:同一 operationId 再次提交,静默成功。
            }
            throw new ApiException(
                    ErrorCode.FEATURE_CONFLICT,
                    HttpStatus.CONFLICT,
                    "featureId 已被占用: " + payload.featureId());
        }

        FeatureStructuralValidator.validate(payload.featureType(), payload.geometry(), payload.properties());

        Instant now = Instant.now();
        SemanticFeatureEntity entity = new SemanticFeatureEntity();
        entity.setId(payload.featureId());
        entity.setRevisionId(revisionId);
        entity.setFeatureType(payload.featureType());
        entity.setGeometry(writeJson(payload.geometry()));
        entity.setProperties(writeJson(payload.properties()));
        entity.setCreatedByOperationId(operationId);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        featureRepository.save(entity);
    }

    private void applyUpdateFeature(UUID revisionId, UpdateFeature payload) {
        SemanticFeatureEntity entity = requireAliveFeature(revisionId, payload.featureId());
        FeatureStructuralValidator.validate(entity.getFeatureType(), payload.geometry(), payload.properties());

        entity.setGeometry(writeJson(payload.geometry()));
        entity.setProperties(writeJson(payload.properties()));
        entity.setUpdatedAt(Instant.now());
        featureRepository.save(entity);
    }

    private void applyDeleteFeature(UUID revisionId, DeleteFeature payload) {
        SemanticFeatureEntity entity = requireAliveFeature(revisionId, payload.featureId());
        Instant now = Instant.now();
        entity.setDeletedAt(now);
        entity.setUpdatedAt(now);
        featureRepository.save(entity);

        // 级联软删除引用该对象的存活关系,否则"关系完整性"不变量被打破
        // (查询存活关系会出现指向已删除对象的悬空引用)。
        relationRepository.findByFromFeatureIdOrToFeatureId(payload.featureId(), payload.featureId()).stream()
                .filter(r -> r.getDeletedAt() == null)
                .forEach(r -> {
                    r.setDeletedAt(now);
                    relationRepository.save(r);
                });
    }

    private void applyCreateRelation(UUID revisionId, UUID operationId, CreateRelation payload) {
        FeatureRelationEntity existing = relationRepository.findById(payload.relationId()).orElse(null);
        if (existing != null) {
            if (operationId.equals(existing.getCreatedByOperationId())) {
                return; // 真重试。
            }
            throw new ApiException(
                    ErrorCode.FEATURE_CONFLICT,
                    HttpStatus.CONFLICT,
                    "relationId 已被占用: " + payload.relationId());
        }

        requireAliveFeature(revisionId, payload.fromFeatureId());
        requireAliveFeature(revisionId, payload.toFeatureId());

        FeatureRelationEntity entity = new FeatureRelationEntity();
        entity.setId(payload.relationId());
        entity.setRevisionId(revisionId);
        entity.setRelationType(payload.relationType());
        entity.setFromFeatureId(payload.fromFeatureId());
        entity.setToFeatureId(payload.toFeatureId());
        entity.setCreatedByOperationId(operationId);
        entity.setCreatedAt(Instant.now());
        relationRepository.save(entity);
    }

    private void applyDeleteRelation(UUID revisionId, DeleteRelation payload) {
        FeatureRelationEntity entity = relationRepository
                .findById(payload.relationId())
                .filter(r -> revisionId.equals(r.getRevisionId()) && r.getDeletedAt() == null)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.FEATURE_VALIDATION_ERROR,
                        HttpStatus.BAD_REQUEST,
                        "relationId 不存在或已被删除: " + payload.relationId()));
        entity.setDeletedAt(Instant.now());
        relationRepository.save(entity);
    }

    /** 查找同一草稿下存活的对象,不存在/已删除/属于别的草稿都视为校验失败。 */
    private SemanticFeatureEntity requireAliveFeature(UUID revisionId, UUID featureId) {
        return featureRepository
                .findById(featureId)
                .filter(f -> revisionId.equals(f.getRevisionId()) && f.getDeletedAt() == null)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.FEATURE_VALIDATION_ERROR,
                        HttpStatus.BAD_REQUEST,
                        "featureId 不存在或已被删除: " + featureId));
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "序列化失败");
        }
    }
}
```

- [ ] **Step 4: 创建 `FeatureController.java`(先只含批次提交端点)**

```java
package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.contracts.SubmitOperationsRequest;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** FeatureModule HTTP 端点(M1-2)。 */
@RestController
@RequestMapping("/api/v1")
public class FeatureController {

    private final FeatureService featureService;

    public FeatureController(FeatureService featureService) {
        this.featureService = featureService;
    }

    /** 幂等提交一批语义对象/关系编辑操作。 */
    @PostMapping("/map-revisions/{revisionId}/feature-operations")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public SubmitOperationsResponse submitFeatureOperations(
            @PathVariable UUID revisionId,
            @RequestHeader("X-Lock-Token") UUID lockToken,
            @Valid @RequestBody SubmitOperationsRequest request,
            Authentication authentication) {
        return featureService.submitFeatureOperations(
                revisionId,
                lockToken,
                request.getExpectedVersion(),
                authentication.getName(),
                request.getOperations());
    }
}
```

- [ ] **Step 5: 创建 Task 6 之前的占位查询端点,让 Step 1 的测试能通过——不,改为直接在本任务把最小可用的 GET /features 端点也加上**

由于 Step 1 的测试同时用到 `GET /map-revisions/{revisionId}/features` 验证查询结果,本任务需要提前实现最小可用的查询能力(完整的 `GET .../relations` 端点、跨草稿隔离等留给 Task 6)。在 `FeatureService.java` 追加:

```java
    public java.util.List<SemanticFeature> listFeatures(UUID revisionId) {
        revisionService.getRevisionOrThrow(revisionId); // 校验 revisionId 存在,否则抛 404
        return featureRepository.findByRevisionIdAndDeletedAtIsNull(revisionId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private SemanticFeature toApiModel(SemanticFeatureEntity entity) {
        SemanticFeature model = new SemanticFeature();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setFeatureType(entity.getFeatureType());
        model.setGeometry(readJson(entity.getGeometry()));
        model.setProperties(readJson(entity.getProperties()));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        model.setUpdatedAt(entity.getUpdatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String value) {
        try {
            return objectMapper.readValue(value, Map.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "反序列化失败");
        }
    }
```

在 `FeatureController.java` 追加:

```java
    /** 列出草稿下全部存活语义对象。 */
    @org.springframework.web.bind.annotation.GetMapping("/map-revisions/{revisionId}/features")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public java.util.List<com.hdmapstudio.studioapi.contracts.SemanticFeature> listFeatures(
            @PathVariable UUID revisionId) {
        return featureService.listFeatures(revisionId);
    }
```

(Task 6 会把这两处内联全限定类名整理成正式 import,并补齐 `GET .../relations` 端点与更完整的测试覆盖——这里先用最小实现让本任务的测试跑通,遵循 TDD 红绿节奏优先于代码整洁度的顺序。)

- [ ] **Step 6: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(2 tests)。

- [ ] **Step 7: 追加幂等/冲突/级联删除/关系完整性/原子性/锁版本集成测试(RED)**

在 `FeatureApiIntegrationTest.java` 的 `creatingFeatureWithMissingRequiredPropertyReturns400AndAppliesNothing` 方法之后追加:

```java
    @Test
    void resubmittingSameCreateFeatureOperationIsIdempotent() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID operationId = UUID.randomUUID();
        UUID featureId = UUID.randomUUID();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                    "featureId":"%s","featureType":"WAYPOINT",
                    "geometry":{"type":"Point","coordinates":[1,2,0.5]},
                    "properties":{"taskType":"PATROL_POINT","label":"gate-1","headingDeg":90}
                  }}
                ]}
                """.formatted(operationId, featureId);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 同一 operationId 重试:静默成功,不产生重复对象。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(0));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void reusingFeatureIdUnderDifferentOperationIdReturnsFeatureConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[1,2,0.5]},
                                    "properties":{"taskType":"PATROL_POINT","label":"gate-1","headingDeg":90}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        // 不同 operationId 复用同一 featureId:409 拒绝,不覆盖已存在内容。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[9,9,0.5]},
                                    "properties":{"taskType":"PATROL_POINT","label":"other","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FEATURE_CONFLICT"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$[0].properties.label").value("gate-1"));
    }

    @Test
    void deletingFeatureCascadesToItsRelations() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureA = UUID.randomUUID();
        UUID featureB = UUID.randomUUID();
        UUID relationId = UUID.randomUUID();

        // 同一批里创建两个对象 + 它们之间的连通关系。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[5,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2,
                                                  "speedLimitKph":5,"enabled":true}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[5,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2,
                                                  "speedLimitKph":5,"enabled":true}
                                  }},
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureA,
                                UUID.randomUUID(), featureB,
                                UUID.randomUUID(), relationId, featureA, featureB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedCount").value(3));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/relations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1));

        // 删除 featureA:引用它的关系应级联软删除。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(UUID.randomUUID(), featureA)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/relations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1)); // 只剩 featureB
    }

    @Test
    void creatingRelationReferencingFeatureFromAnotherRevisionIsRejected() throws Exception {
        String sessionA = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String sessionB = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lockA = acquireLock(sessionA, editorToken);
        var lockB = acquireLock(sessionB, editorToken);
        UUID featureInA = UUID.randomUUID();
        UUID featureInB = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockA.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockA.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureInA)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockB.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockB.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"b","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureInB,
                                UUID.randomUUID(), UUID.randomUUID(), featureInA, featureInB)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }

    @Test
    void batchWithOneInvalidOperationRollsBackEntireBatch() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID validFeature = UUID.randomUUID();
        UUID invalidFeature = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"ok","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT"}
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), validFeature, UUID.randomUUID(), invalidFeature)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void submittingFeatureOperationsWithoutValidLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void submittingFeatureOperationsWithStaleExpectedVersionReturnsRevisionConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // FeatureService.submitFeatureOperations 只是 RevisionService.submitOperations
        // 的一层薄封装,REVISION_CONFLICT 的完整场景已经在 RevisionApiIntegrationTest
        // 里覆盖过;这里只需确认 FeatureModule 的接线没有破坏这个行为
        // (比如错误地吞掉异常、或者在校验版本号之前就已经写入了数据)。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":99,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void creatingRelationReferencingNonExistentFeatureIsRejected() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), UUID.randomUUID(),
                                UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }

    @Test
    void creatingRelationReferencingSoftDeletedFeatureIsRejected() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureA = UUID.randomUUID();
        UUID featureB = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[1,1,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"b","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureA,
                                UUID.randomUUID(), featureB,
                                UUID.randomUUID(), featureA)))
                .andExpect(status().isOk());

        // featureA 已软删除,拿它建关系应该被拒绝,而不是静默建出一条指向
        // 已删除对象的关系。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID(), featureA, featureB)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }
```

(这几步引用了 `GET .../relations` 端点,下一步会一并把它加上,与 Step 5 的"最小可用查询"是同一批工作。)

- [ ] **Step 8: 在 `FeatureService.java` 追加 `listRelations`,在 `FeatureController.java` 追加对应端点**

在 `FeatureService.java` 的 `listFeatures` 方法之后插入:

```java
    public java.util.List<com.hdmapstudio.studioapi.contracts.FeatureRelation> listRelations(UUID revisionId) {
        revisionService.getRevisionOrThrow(revisionId);
        return relationRepository.findByRevisionIdAndDeletedAtIsNull(revisionId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private com.hdmapstudio.studioapi.contracts.FeatureRelation toApiModel(FeatureRelationEntity entity) {
        var model = new com.hdmapstudio.studioapi.contracts.FeatureRelation();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setRelationType(entity.getRelationType());
        model.setFromFeatureId(entity.getFromFeatureId());
        model.setToFeatureId(entity.getToFeatureId());
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
```

在 `FeatureController.java` 的 `listFeatures` 方法之后插入:

```java
    /** 列出草稿下全部存活对象关系。 */
    @org.springframework.web.bind.annotation.GetMapping("/map-revisions/{revisionId}/relations")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public java.util.List<com.hdmapstudio.studioapi.contracts.FeatureRelation> listRelations(
            @PathVariable UUID revisionId) {
        return featureService.listRelations(revisionId);
    }
```

- [ ] **Step 9: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(11 tests)。

- [ ] **Step 10: 运行 studio-api 全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: BUILD SUCCESS。

- [ ] **Step 11: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureController.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureApiIntegrationTest.java
git commit -m "feat(studio-api): FeatureModule 批次提交写路径与查询端点"
```

---

### Task 6: 收尾——import 整理、跨草稿隔离测试补强、文档更新

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureController.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureApiIntegrationTest.java`
- Modify: `docs/implementation-status.md`

**Interfaces:**
- 无新公开接口;本任务是代码整洁度收尾 + 补齐 Task 5 因 TDD 节奏而暂缓的两个测试场景(软删除后查询不可见但记录仍在的直接验证、跨草稿隔离的 GET 层面验证)+ 里程碑文档更新。

- [ ] **Step 1: 整理 `FeatureService.java` 顶部 import,去掉 Step 5/8 遗留的内联全限定类名**

在文件顶部 import 区新增(与既有 import 合并,按字母序插入):
```java
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import java.util.List;
```

把方法体里所有 `java.util.List<...>` 替换成 `List<...>`,`com.hdmapstudio.studioapi.contracts.FeatureRelation` 替换成 `FeatureRelation`,`com.hdmapstudio.studioapi.contracts.SemanticFeature`(如果 Step 5 里也用了内联全限定名)替换成已经导入的 `SemanticFeature`。

- [ ] **Step 2: 整理 `FeatureController.java` 顶部 import,同上**

在文件顶部 import 区新增:
```java
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
```

把方法签名里的内联全限定名替换成已导入的短名。

- [ ] **Step 3: 编译验证 import 整理没有破坏任何东西**

Run: `mvn -q -f services/studio-api/pom.xml compile`
Expected: BUILD SUCCESS。

- [ ] **Step 4: 追加两个补强测试(RED,虽然预期一次性通过——这是给已有实现补测试覆盖,不是新功能)**

先在 `FeatureApiIntegrationTest.java` 的字段声明区(`@Autowired private ObjectMapper objectMapper;` 那一行)之后新增一个自动注入字段,供下面的测试直接查仓储用:
```java
    @Autowired private SemanticFeatureRepository featureRepository;
```
`SemanticFeatureRepository` 与 `FeatureApiIntegrationTest` 同属 `com.hdmapstudio.studioapi.feature` 包,不需要新增 import。

在 `FeatureApiIntegrationTest.java` 的最后一个测试方法之后、`private record AcquiredLock` 之前追加:

```java
    @Test
    void deletedFeatureIsExcludedFromListingButRowStillExistsWithDeletedAtSet() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"DOCK",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"dockType":"CHARGING","headingDeg":0,"clearanceMeters":1}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());

        // 光凭 API 查不到不足以证明"软删除"而非"物理删除"——直接查仓储确认
        // 物理记录仍在、deleted_at 确实被打上了时间戳。
        SemanticFeatureEntity entity = featureRepository.findById(featureId).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(entity.getDeletedAt()).isNotNull();
    }

    @Test
    void featuresInOneRevisionAreNotVisibleFromAnotherRevision() throws Exception {
        String sessionA = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String sessionB = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lockA = acquireLock(sessionA, editorToken);
        var lockB = acquireLock(sessionB, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockA.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockA.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"FACILITY",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[1,0,0]]},
                                    "properties":{"facilityType":"STOP_LINE","riskLevel":"LOW"}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lockB.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }
```

- [ ] **Step 5: 运行测试验证通过**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest -DfailIfNoTests=false`
Expected: PASS(13 tests)。

- [ ] **Step 6: 运行全量测试与 bootstrap 确认无回归**

Run:
```bash
mvn -q -f services/studio-api/pom.xml test
pnpm run bootstrap
```
Expected: 两条命令都成功退出。

- [ ] **Step 7: 更新 `docs/implementation-status.md` 里程碑总览表**

找到里程碑总览表里 M1-1 那一行(`docs/implementation-status.md` 顶部的表格),在其后新增一行:

```
| M1-2 | 语义对象后端(FeatureModule) | ✅ 完成(批次提交/结构性校验/软删除级联/幂等冲突判定/查询端点,单元测试 19 + 集成测试 13) |
```

然后在 M1-1 章节(`## M1-1:编辑协议地基` 及其内容)之后、下一个 `## ` 标题之前,插入新章节:

```markdown
## M1-2:语义对象后端(FeatureModule)

**提交范围**: `<first>..<last>`(<N> 次提交)
**分支**: `m1-2-feature-module`(合并前状态)

### 产出物

- **Contracts 扩展**:`SemanticFeature`/`FeatureRelation` schema;`FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT` 错误码;3 个新路径(批次提交/列出对象/列出关系),批次提交复用 M1-1 已有的 `SubmitOperationsRequest`/`SubmitOperationsResponse`/`EditOperationInput`,不新增重复类型。
- **V3 迁移**:`semantic_feature`(单表多态,覆盖蓝图 4.2 五类对象)+ `feature_relation`(关系域)。
- **Payload 解析与结构性校验器**:纯函数,不依赖 Spring 容器,19 个单元测试覆盖五类对象的必填属性/几何形状规则。
- **FeatureService 写路径**:复用 M1-1 已合并的 `RevisionService.submitOperations` 做锁/版本校验,不修改其代码;创建操作按 `created_by_operation_id` 区分"真重试"(静默成功)与"ID 冲突"(409 `FEATURE_CONFLICT`);`DELETE_FEATURE` 级联软删除引用它的存活关系。
- **查询端点**:列出草稿下存活对象/关系,跨草稿隔离。

### 测试结果

- `mvn -f services/studio-api/pom.xml test -Dtest=FeatureOperationPayloadParserTest,FeatureStructuralValidatorTest` → 19 tests, 0 failures(纯单元测试)
- `mvn -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest` → 13 tests, 0 failures(集成测试:结构性校验、幂等重放、ID 冲突、级联软删除、跨草稿隔离、原子性、锁/版本集成)
- `mvn -f services/studio-api/pom.xml test` → 全量通过,无回归
- `pnpm run bootstrap` → 退出码 0

### 交接契约(M1-3/M1-4/M2 固定接口)

- `FeatureService` 的公开方法(`submitFeatureOperations`/`listFeatures`/`listRelations`)是后续前端与 M2 `ValidationModule` 读取当前草稿语义对象状态的唯一入口。
- `edit_operation.type` 新增 5 个取值:`CREATE_FEATURE`/`UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION`/`DELETE_RELATION`。
- `semantic_feature`/`feature_relation` 的 `geometry`/`properties` 是 `TEXT` 列存 JSON 字符串;M2 引入 PostGIS 空间查询能力时新增 `geometry`/`jsonb` 类型列并做一次性回填迁移,不是破坏性变更。
- `created_by_operation_id` 只用于创建操作的重试/冲突判定,不是通用审计字段——完整审计轨迹在 `edit_operation` 表。
```

(实际提交时需用真实的提交哈希与提交次数替换 `<first>..<last>`/`<N>` 占位符;若 SDD 执行过程中测试数量与本计划预估的 19/13 不一致,以实际跑出来的数字为准。)

- [ ] **Step 8: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/feature/FeatureController.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/feature/FeatureApiIntegrationTest.java \
  docs/implementation-status.md
git commit -m "chore(studio-api): FeatureModule 收尾——import 整理、跨草稿隔离测试补强、里程碑文档"
```

---

## M1-2 完成后交给后续里程碑的契约

- `FeatureService` 的公开方法(`submitFeatureOperations`/`listFeatures`/`listRelations`)是 M1-3(三维拾取)/M1-4(编辑工具与保存队列)前端、以及未来 M2 `ValidationModule` 读取当前草稿语义对象状态的唯一入口。
- `edit_operation.type` 新增 5 个 `FeatureModule` 定义的取值:`CREATE_FEATURE`/`UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION`/`DELETE_RELATION`。后续模块新增操作类型需在自己的模块文档里追加记录,不能与这 5 个已占用的名字冲突。
- `semantic_feature`/`feature_relation` 的 `geometry`/`properties` 是 `TEXT` 列存 JSON 字符串;M2 引入 PostGIS 空间查询能力时需要新增 `geometry`/`jsonb` 类型列并做一次性回填迁移,不是破坏性变更,不需要改现有列。
- `created_by_operation_id` 只用于创建操作的重试/冲突判定,不是通用审计字段——完整审计轨迹(谁在什么时候改了什么)在 `edit_operation` 表,查询审计历史应该查那张表而不是 `semantic_feature`/`feature_relation`。
- `FeatureModule` 目前只做结构性校验(必填属性齐全、几何形状合法、引用对象存在未删除);M2 `ValidationModule` 引入质量校验(自交、断连、方向兼容、地面置信度、最小长度等)时,应该是新增独立的校验流程,不应该修改 `FeatureService.applyOperation` 里已经稳定的写路径逻辑。
- `feature_type` 子类型(`properties.zoneType`/`taskType`/`dockType`/`facilityType`)目前不做值域校验,只校验键存在——如果后续里程碑发现前端表单之外还需要后端值域校验,应该在 `FeatureStructuralValidator` 里新增,不需要改数据模型。
