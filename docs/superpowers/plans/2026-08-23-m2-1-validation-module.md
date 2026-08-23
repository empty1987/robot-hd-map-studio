# M2-1:契约扩展 + V4 迁移 + ValidationModule 骨架 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 建立"冻结草稿快照 → 创建 ValidationRun → 查询结果"这条链路的后端骨架,让后续 M2-2 的 map-worker 有稳定的输入契约和持久化目标可以对接。

**Architecture:** 新增 `ValidationModule`(studio-api),复用 M1 已确立的 Spring Data JDBC + `ApiException` + `@PreAuthorize` 模式。快照冻结在单个事务内读取草稿全部存活对象、序列化为**规范化 JSON**(键排序 + 坐标定长格式化,保证同内容同哈希)、算 sha256、写入不可变的 `revision_snapshot` 表。本片**不实现任何校验规则、不调用 map-worker**——`ValidationRun` 创建后直接停在 `RUNNING`,由 M2-2 接上 Worker 调用。

**Tech Stack:** Java 21 / Spring Boot 3.3.4、Spring Data JDBC(非 JPA)、Flyway、PostgreSQL、Jackson、Testcontainers、MockMvc

**Spec:** [docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](../specs/2026-08-23-m2-quality-lanelet2-design.md)

## Global Constraints

- **规则集版本常量为 `2026.1`**——写进 `ValidationRun.ruleSetVersion`,本片以常量形式定义,不做成配置项。
- **`ValidationRun` 与 `MapPackage` 只能指向不可变快照**,绝不允许指向可变工作副本;快照表只增不改,没有 UPDATE 路径。
- **规范化 JSON 必须保证确定性**:同样的草稿内容在任意次数、任意顺序的调用下必须产生**逐字节相同**的 JSON 与哈希。
- **两个 `FAILED` 语义不同,不可混用**:`ValidationRun.status=FAILED` 表示校验运行本身出错(Worker 崩溃/超时/快照读取失败),`BLOCKED` 表示规则跑完有阻塞项。本片只会产生 `RUNNING`。
- **JSON 存 TEXT 不用 JSONB;不建 PostGIS geometry 列**(空间计算全在 Worker)——沿用 M1-2 V3 迁移已确立的约定。
- **客户端生成主键的实体必须实现 `Persistable<UUID>`** 并用 `@Transient boolean isNew` + `@PersistenceCreator` 双构造器,否则 Spring Data JDBC 会把首次插入误判为 UPDATE 导致数据静默丢失(M1-1/M1-2 已踩过)。本片的实体主键均由服务端生成,仍需遵守该模式。
- **契约先行**:先改 `packages/contracts/openapi/studio-api.yaml`,再跑代码生成,后端只消费生成出来的 `com.hdmapstudio.studioapi.contracts.*` 类型,不手写重复 DTO。
- 每个任务完成后跑 `mvn -f services/studio-api/pom.xml test`,必须 BUILD SUCCESS 才能进入下一个任务。

---

### Task 1:契约扩展(ValidationRun / ValidationIssue / 错误码 / 端点)

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Modify: `packages/contracts/src/__typecheck__/` 下新建 `validation.typecheck.ts`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`

**Interfaces:**
- Produces:
  - Java 生成类型 `com.hdmapstudio.studioapi.contracts.ValidationRun`,含 `getId()/getRevisionId()/getSnapshotHash()/getRuleSetVersion()/getStatus()/getStartedAt()/getFinishedAt()/getSummary()`
  - `com.hdmapstudio.studioapi.contracts.ValidationIssue`,含 `getId()/getValidationRunId()/getCode()/getSeverity()/getMessage()/getFeatureId()/getAnchor()`
  - `com.hdmapstudio.studioapi.contracts.ValidationIssueAnchor`,含 `getX()/getY()/getZ()`
  - `com.hdmapstudio.studioapi.contracts.ValidationSummary`,含 `getBlockingCount()/getWarningCount()/getByLayer()`
  - `ValidationRun.StatusEnum` 取值 `RUNNING/PASSED/BLOCKED/FAILED`
  - `ValidationIssue.SeverityEnum` 取值 `BLOCKING/WARNING`
  - `ErrorCode` 新增 `VALIDATION_RUN_NOT_FOUND`/`VALIDATION_NOT_PASSED`/`BUILD_FAILED`/`SNAPSHOT_NOT_FOUND`
  - TS 类型 `components["schemas"]["ValidationRun"]` 等,供 M2-4 前端消费

- [ ] **Step 1:在 contracts YAML 的 `ErrorCode` 枚举末尾追加四个错误码**

在 `packages/contracts/openapi/studio-api.yaml` 中找到 `ErrorCode:` 的 `enum:` 列表(当前最后两项是 `VALIDATION_ERROR`、`INTERNAL_ERROR`),在 `VALIDATION_ERROR` 之后、`INTERNAL_ERROR` 之前插入:

```yaml
        - VALIDATION_RUN_NOT_FOUND
        - VALIDATION_NOT_PASSED
        - BUILD_FAILED
        - SNAPSHOT_NOT_FOUND
```

保持 `INTERNAL_ERROR` 是最后一项(与现有排列惯例一致:具体业务错误在前,兜底在后)。

- [ ] **Step 2:在 YAML 的 `components.schemas` 下新增四个 schema**

追加到 `MapRevision` 相关 schema 之后(文件中 schema 大致按模块分组,放在 revision/feature 相关之后即可):

```yaml
    ValidationSummary:
      type: object
      required: [blockingCount, warningCount, byLayer]
      properties:
        blockingCount:
          type: integer
          format: int32
        warningCount:
          type: integer
          format: int32
        byLayer:
          type: object
          description: 各规则层的问题数,键为层前缀(INPUT/GEO/TOPO/BIZ/LL2)
          additionalProperties:
            type: integer
            format: int32

    ValidationRun:
      type: object
      required: [id, revisionId, snapshotHash, ruleSetVersion, status, startedAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        revisionId:
          type: string
          format: uuid
        snapshotHash:
          type: string
          description: 冻结快照的 sha256,哈希链的一环
        ruleSetVersion:
          type: string
          description: 规则集版本,规则变更可追溯
        status:
          type: string
          enum: [RUNNING, PASSED, BLOCKED, FAILED]
          description: >
            RUNNING=运行中;PASSED=规则跑完无阻塞项;BLOCKED=规则跑完有阻塞项(业务结论);
            FAILED=校验运行本身出错(系统故障,与 BLOCKED 语义不同)
        startedAt:
          type: string
          format: date-time
          readOnly: true
        finishedAt:
          type: string
          format: date-time
          nullable: true
          readOnly: true
        summary:
          $ref: "#/components/schemas/ValidationSummary"

    ValidationIssueAnchor:
      type: object
      required: [x, y, z]
      description: 问题的三维锚点,前端相机飞行目标
      properties:
        x:
          type: number
          format: double
        y:
          type: number
          format: double
        z:
          type: number
          format: double

    ValidationIssue:
      type: object
      required: [id, validationRunId, code, severity, message, anchor]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        validationRunId:
          type: string
          format: uuid
        code:
          type: string
          description: 规则码,如 TOPO-201
        severity:
          type: string
          enum: [BLOCKING, WARNING]
        message:
          type: string
        featureId:
          type: string
          format: uuid
          nullable: true
          description: 可选——跨对象问题(如 INPUT-001)无此字段
        anchor:
          $ref: "#/components/schemas/ValidationIssueAnchor"
```

- [ ] **Step 3:在 YAML 的 `paths` 下新增三个端点**

```yaml
  /map-sessions/{sessionId}/revision/validate:
    post:
      summary: 冻结当前草稿快照并创建校验运行
      operationId: startValidation
      parameters:
        - name: sessionId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 校验运行已创建
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ValidationRun"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /validation-runs/{validationRunId}:
    get:
      summary: 读取校验运行状态与摘要
      operationId: getValidationRun
      parameters:
        - name: validationRunId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 校验运行详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ValidationRun"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /validation-runs/{validationRunId}/issues:
    get:
      summary: 列出校验运行的全部问题
      operationId: listValidationIssues
      parameters:
        - name: validationRunId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 问题列表
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: "#/components/schemas/ValidationIssue"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
```

先打开 YAML 确认 `components.responses` 下 `Unauthorized`/`Forbidden`/`NotFound` 的实际名称,照抄现有端点的引用写法;若名称不同,按文件里实际的来。

- [ ] **Step 4:新建 TS 类型断言文件**

创建 `packages/contracts/src/__typecheck__/validation.typecheck.ts`,参照同目录 `feature.typecheck.ts` 的写法:

```typescript
/**
 * M2 ValidationModule 契约类型断言。
 * 编译期验证生成的类型形状符合预期,不产出运行时代码。
 */
import type { components } from "../generated/schema.js";

type ValidationRun = components["schemas"]["ValidationRun"];
type ValidationIssue = components["schemas"]["ValidationIssue"];
type ValidationSummary = components["schemas"]["ValidationSummary"];

// status 必须是四个字面量的联合
const runningStatus: ValidationRun["status"] = "RUNNING";
const passedStatus: ValidationRun["status"] = "PASSED";
const blockedStatus: ValidationRun["status"] = "BLOCKED";
const failedStatus: ValidationRun["status"] = "FAILED";
void runningStatus;
void passedStatus;
void blockedStatus;
void failedStatus;

// severity 必须是两个字面量的联合
const blocking: ValidationIssue["severity"] = "BLOCKING";
const warning: ValidationIssue["severity"] = "WARNING";
void blocking;
void warning;

// anchor 必填且含三个 number 分量
const anchor: ValidationIssue["anchor"] = { x: 1, y: 2, z: 3 };
void anchor;

// summary 的 byLayer 是字符串到数字的映射
const summary: ValidationSummary = {
  blockingCount: 0,
  warningCount: 0,
  byLayer: { TOPO: 1 },
};
void summary;
```

先读 `feature.typecheck.ts` 确认导入路径与文件风格,与之保持一致。

- [ ] **Step 5:跑代码生成,确认两侧类型都产出**

```bash
pnpm run bootstrap
```

预期:退出码 0。若 Java 侧生成失败,检查 YAML 缩进与 `$ref` 路径。

- [ ] **Step 6:在 Java 冒烟测试里断言新类型存在**

在 `GeneratedContractsSmokeTest.java` 中新增一个测试方法(参照文件里既有方法的写法):

```java
    @Test
    void validationSchemasAreGenerated() {
        ValidationRun run = new ValidationRun();
        run.setStatus(ValidationRun.StatusEnum.RUNNING);
        run.setRuleSetVersion("2026.1");
        assertThat(run.getStatus()).isEqualTo(ValidationRun.StatusEnum.RUNNING);

        ValidationIssueAnchor anchor = new ValidationIssueAnchor();
        anchor.setX(1.0);
        anchor.setY(2.0);
        anchor.setZ(3.0);

        ValidationIssue issue = new ValidationIssue();
        issue.setCode("TOPO-201");
        issue.setSeverity(ValidationIssue.SeverityEnum.BLOCKING);
        issue.setAnchor(anchor);
        assertThat(issue.getAnchor().getZ()).isEqualTo(3.0);

        // 四个新错误码可用
        assertThat(ErrorCode.VALIDATION_RUN_NOT_FOUND).isNotNull();
        assertThat(ErrorCode.VALIDATION_NOT_PASSED).isNotNull();
        assertThat(ErrorCode.BUILD_FAILED).isNotNull();
        assertThat(ErrorCode.SNAPSHOT_NOT_FOUND).isNotNull();
    }
```

补齐所需 import(`com.hdmapstudio.studioapi.contracts.ValidationRun` 等)。生成类的 setter 名称以实际生成结果为准——若 openapi-generator 对某字段产出的方法名与上面不同,以生成代码为准修改测试,不要反过来改 YAML 迁就。

- [ ] **Step 7:运行冒烟测试**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=GeneratedContractsSmokeTest
```

预期:BUILD SUCCESS,新增方法通过。

- [ ] **Step 8:提交**

```bash
git add packages/contracts services/studio-api/src/test
git commit -m "feat(contracts): 新增 ValidationRun/ValidationIssue schema 与四个 M2 错误码"
```

---

### Task 2:V4 数据库迁移

**Files:**
- Create: `services/studio-api/src/main/resources/db/migration/V4__validation_module.sql`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`

**Interfaces:**
- Produces:表 `revision_snapshot`、`validation_run`、`validation_issue`,列名 snake_case;`map_package` 表**不在本片创建**(留给 M2-6,避免建一张本片没有任何代码写入的空表)

- [ ] **Step 1:读现有迁移确认风格**

```bash
cat services/studio-api/src/main/resources/db/migration/V3__feature_module.sql
```

注意 V3 的中文注释密度、`REFERENCES` 写法、部分索引(`WHERE deleted_at IS NULL`)的用法——V4 保持同样风格。

- [ ] **Step 2:写 V4 迁移**

创建 `services/studio-api/src/main/resources/db/migration/V4__validation_module.sql`:

```sql
-- revision_snapshot:草稿的不可变冻结快照(M2-1 ValidationModule)。
--
-- 存整份规范化 JSON 而不是只存哈希:构建阶段(M2-6)必须复用与校验完全相同的
-- 输入。若只存哈希、构建时重新读草稿,"校验通过的内容"与"实际构建的内容"可能
-- 已经不是同一份,哈希链就断了。整份快照是 MapPackage 可追溯性的基础。
--
-- 本表只增不改,没有 UPDATE 路径——任何"修改快照"的需求都是设计错误。
CREATE TABLE revision_snapshot (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    snapshot_hash TEXT NOT NULL,          -- 规范化 JSON 的 sha256(64 位十六进制)
    content TEXT NOT NULL,                -- 规范化 JSON 全文
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 同一草稿的多次快照按时间排列,支撑"最近一次校验用的是哪份快照"这类查询。
CREATE INDEX idx_revision_snapshot_revision ON revision_snapshot (revision_id, created_at DESC);

-- 相同内容的草稿重复提交校验会产生相同 snapshot_hash。这里**不加** UNIQUE 约束:
-- 每次校验都是一次独立的运行记录,允许同一份内容被校验多次(例如规则集版本升级后
-- 重跑)。去重由业务层按需决定,不由 schema 强制。
CREATE INDEX idx_revision_snapshot_hash ON revision_snapshot (snapshot_hash);

-- validation_run:一次校验运行。
--
-- status 语义(两个"失败"必须区分):
--   RUNNING  运行中
--   PASSED   规则跑完,无阻塞项
--   BLOCKED  规则跑完,有阻塞项——这是业务结论,用户去修问题
--   FAILED   校验运行本身出错(Worker 崩溃/超时/快照读取失败)——系统故障,重试即可
CREATE TABLE validation_run (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    snapshot_id UUID NOT NULL REFERENCES revision_snapshot (id),
    rule_set_version TEXT NOT NULL,
    status TEXT NOT NULL,
    summary TEXT,                         -- ValidationSummary 的 JSON,RUNNING 期间为 NULL
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ               -- 仍在 RUNNING 时为 NULL
);

CREATE INDEX idx_validation_run_revision ON validation_run (revision_id, started_at DESC);

-- validation_issue:校验发现的单条问题。
--
-- anchor_x/y/z 是必填的三维锚点(前端相机飞行目标),不是可选装饰:
-- "通道 A 末端与通道 B 起点断开 0.8 米"这类跨对象问题,只有 feature_id 无法定位到
-- 断点,必须有独立锚点坐标。
--
-- feature_id 可空:INPUT-0xx 这类问题不属于任何单个对象。这里**不加**外键约束——
-- 快照是冻结的历史事实,而 semantic_feature 会被后续编辑软删除;加外键会让"删掉
-- 被报错的对象"这个最自然的修复动作反而违反约束。
CREATE TABLE validation_issue (
    id UUID PRIMARY KEY,
    validation_run_id UUID NOT NULL REFERENCES validation_run (id),
    code TEXT NOT NULL,                   -- 规则码,如 TOPO-201
    severity TEXT NOT NULL,               -- BLOCKING / WARNING
    message TEXT NOT NULL,
    feature_id UUID,                      -- 可空,见上方注释
    anchor_x DOUBLE PRECISION NOT NULL,
    anchor_y DOUBLE PRECISION NOT NULL,
    anchor_z DOUBLE PRECISION NOT NULL
);

CREATE INDEX idx_validation_issue_run ON validation_issue (validation_run_id);
```

- [ ] **Step 3:在 FlywayMigrationTest 中断言新表存在**

先读现有测试:

```bash
cat services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
```

按文件里既有的断言写法(它当前断言 V1 建的表存在),追加对三张新表的断言。若现有测试是查 `information_schema.tables`,照同样方式加:

```java
    @Test
    void v4CreatesValidationTables() {
        assertTableExists("revision_snapshot");
        assertTableExists("validation_run");
        assertTableExists("validation_issue");
    }
```

`assertTableExists` 若现有文件中没有这个辅助方法,按文件里已有的查询方式内联写出等价断言,不要凭空引入不存在的工具方法。

- [ ] **Step 4:运行迁移测试**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest
```

预期:BUILD SUCCESS。Flyway 应用 V1→V4 四个迁移,三张新表存在。

- [ ] **Step 5:提交**

```bash
git add services/studio-api/src/main/resources/db/migration services/studio-api/src/test
git commit -m "feat(studio-api): V4 迁移建 revision_snapshot/validation_run/validation_issue 三表"
```

---

### Task 3:规范化 JSON 序列化(确定性哈希的基础)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/SnapshotSerializer.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/SnapshotSerializerTest.java`

**Interfaces:**
- Consumes:`com.hdmapstudio.studioapi.contracts.SemanticFeature`、`FeatureRelation`(M1-2 已有)
- Produces:
  - `public String serialize(List<SemanticFeature> features, List<FeatureRelation> relations, SnapshotContext context)` → 规范化 JSON 字符串
  - `public String sha256(String canonicalJson)` → 64 位小写十六进制
  - `public record SnapshotContext(UUID revisionId, UUID pointCloudAssetId, String pointCloudSha256, Integer srid, BigDecimal originX, BigDecimal originY, BigDecimal originZ)`

  **两处已核实的类型事实,不要凭记忆写**:
  1. `CoordinateOrigin` 的形状是 `{srid, x, y, z}` 四个标量字段(`packages/contracts/openapi/studio-api.yaml:498-509`),不是坐标数组。
  2. x/y/z 的 Java 类型是 **`BigDecimal`** 不是 `Double`(`AssetService.toApiModel` 用 `BigDecimal.valueOf(...)` 填充)。这对哈希确定性有直接影响:`BigDecimal` 的 `toString()` 会保留标度(scale),`1.0` 与 `1.00` 是不同字符串但数值相等。序列化时必须用 `stripTrailingZeros().toPlainString()` 规范化,否则同一坐标的不同标度表示会产生不同哈希。

这是纯函数式的工具类,不依赖 Spring 容器(可直接 `new`),测试不需要起 Spring 上下文。

- [ ] **Step 1:先写失败的测试——确定性**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/SnapshotSerializerTest.java`:

```java
package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 快照规范化序列化的确定性测试(M2-1)。
 *
 * <p>核心不变量:同样的草稿内容,无论调用多少次、对象以什么顺序传入、properties
 * 的键以什么顺序构造,都必须产出**逐字节相同**的 JSON 和哈希。这是整条哈希链
 * (PointCloudAsset.sha256 → revisionSnapshotHash → lanelet2Sha256 → 包清单)
 * 的地基,一旦不确定,"校验通过的内容"和"构建的内容"就无法证明是同一份。
 */
class SnapshotSerializerTest {

    private final SnapshotSerializer serializer = new SnapshotSerializer(new ObjectMapper());

    private static final UUID REVISION_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ASSET_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private SnapshotSerializer.SnapshotContext context() {
        return new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", 4547,
                new BigDecimal("1.0"), new BigDecimal("2.0"), new BigDecimal("3.0"));
    }

    private SemanticFeature feature(UUID id, String type, Map<String, Object> properties) {
        SemanticFeature f = new SemanticFeature();
        f.setId(id);
        f.setRevisionId(REVISION_ID);
        f.setFeatureType(type);
        f.setGeometry(Map.of("type", "Point", "coordinates", List.of(1.0, 2.0, 3.0)));
        f.setProperties(properties);
        f.setCreatedAt(OffsetDateTime.of(2026, 8, 23, 10, 0, 0, 0, ZoneOffset.UTC));
        f.setUpdatedAt(OffsetDateTime.of(2026, 8, 23, 10, 0, 0, 0, ZoneOffset.UTC));
        return f;
    }

    @Test
    void sameContentProducesIdenticalJsonAcrossCalls() {
        var f = feature(UUID.fromString("33333333-3333-3333-3333-333333333333"), "WAYPOINT",
                Map.of("taskType", "PATROL_POINT", "label", "wp-1"));

        String first = serializer.serialize(List.of(f), List.of(), context());
        String second = serializer.serialize(List.of(f), List.of(), context());

        assertThat(first).isEqualTo(second);
    }

    @Test
    void featureOrderDoesNotAffectOutput() {
        var a = feature(UUID.fromString("33333333-3333-3333-3333-333333333333"), "WAYPOINT",
                Map.of("label", "a"));
        var b = feature(UUID.fromString("44444444-4444-4444-4444-444444444444"), "WAYPOINT",
                Map.of("label", "b"));

        String ab = serializer.serialize(List.of(a, b), List.of(), context());
        String ba = serializer.serialize(List.of(b, a), List.of(), context());

        assertThat(ab).isEqualTo(ba);
    }

    @Test
    void propertyKeyInsertionOrderDoesNotAffectOutput() {
        // 用 LinkedHashMap 显式构造两种不同的键插入顺序
        var ordered1 = new java.util.LinkedHashMap<String, Object>();
        ordered1.put("alpha", 1);
        ordered1.put("beta", 2);

        var ordered2 = new java.util.LinkedHashMap<String, Object>();
        ordered2.put("beta", 2);
        ordered2.put("alpha", 1);

        var id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String first = serializer.serialize(List.of(feature(id, "WAYPOINT", ordered1)), List.of(), context());
        String second = serializer.serialize(List.of(feature(id, "WAYPOINT", ordered2)), List.of(), context());

        assertThat(first).isEqualTo(second);
    }

    @Test
    void differentContentProducesDifferentHash() {
        var id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String a = serializer.serialize(List.of(feature(id, "WAYPOINT", Map.of("label", "a"))), List.of(), context());
        String b = serializer.serialize(List.of(feature(id, "WAYPOINT", Map.of("label", "b"))), List.of(), context());

        assertThat(serializer.sha256(a)).isNotEqualTo(serializer.sha256(b));
    }

    @Test
    void sha256IsLowercaseHexOf64Chars() {
        String json = serializer.serialize(List.of(), List.of(), context());
        String hash = serializer.sha256(json);

        assertThat(hash).hasSize(64);
        assertThat(hash).matches("[0-9a-f]{64}");
    }

    @Test
    void emptyDraftStillSerializesDeterministically() {
        String first = serializer.serialize(List.of(), List.of(), context());
        String second = serializer.serialize(List.of(), List.of(), context());

        assertThat(first).isEqualTo(second);
        assertThat(serializer.sha256(first)).isEqualTo(serializer.sha256(second));
    }

    @Test
    void bigDecimalScaleDoesNotAffectHash() {
        // 1.0 与 1.00 数值相等但 BigDecimal.toString() 不同。坐标基准来自
        // AssetService.toApiModel 的 BigDecimal.valueOf(double),标度取决于
        // double 的十进制表示,同一个原点在不同调用路径下可能带不同标度。
        // 若不规范化,同一份草稿会因为标度差异产生不同哈希——哈希链直接失效。
        var scaled = new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", 4547,
                new BigDecimal("1.00"), new BigDecimal("2.000"), new BigDecimal("3.0"));

        String withScale1 = serializer.serialize(List.of(), List.of(), context());
        String withScale2 = serializer.serialize(List.of(), List.of(), scaled);

        assertThat(serializer.sha256(withScale1)).isEqualTo(serializer.sha256(withScale2));
    }

    @Test
    void nullOriginDoesNotCrash() {
        // 资产可能尚未写入坐标基准(理论上被 ASSET_COORDINATE_ORIGIN_MISSING 挡住,
        // 但序列化器不应假设上游一定校验过)
        var noOrigin = new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", null, null, null, null);

        String json = serializer.serialize(List.of(), List.of(), noOrigin);

        assertThat(json).isNotBlank();
        assertThat(serializer.sha256(json)).hasSize(64);
    }
}
```

- [ ] **Step 2:运行测试确认失败**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=SnapshotSerializerTest
```

预期:编译失败,`SnapshotSerializer` 不存在。

- [ ] **Step 3:实现 SnapshotSerializer**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/SnapshotSerializer.java`:

```java
package com.hdmapstudio.studioapi.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 草稿快照的规范化序列化与哈希(M2-1)。
 *
 * <p>"规范化"意味着同样的内容必然产出逐字节相同的 JSON:对象按 id 排序、所有
 * JSON 对象的键按字典序排序、时间统一为 UTC ISO-8601。这是哈希链
 * (PointCloudAsset.sha256 → revisionSnapshotHash → lanelet2Sha256 → 包清单)
 * 能成立的前提——哈希不确定,就无法证明"校验通过的内容"与"构建的内容"是同一份。
 *
 * <p>本类是纯函数式的,不持有任何可变状态,可直接 {@code new} 出来单测,不需要
 * Spring 上下文。标注 {@code @Component} 只是为了让 ValidationService 能注入。
 */
@Component
public class SnapshotSerializer {

    private final ObjectMapper objectMapper;

    public SnapshotSerializer(ObjectMapper objectMapper) {
        // 复制一份并开启键排序,不改动传入的共享 ObjectMapper——那个实例被整个
        // 应用的 HTTP 序列化共用,在这里改它的全局配置会影响所有 API 响应。
        this.objectMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    /**
     * 快照的上下文信息:让快照自身携带哈希链上游的事实,而不只是几何对象。
     * 这样 Worker 拿到快照就有判定 INPUT-0xx 所需的全部输入,不必回查数据库。
     */
    public record SnapshotContext(
            UUID revisionId,
            UUID pointCloudAssetId,
            String pointCloudSha256,
            Integer srid,
            BigDecimal originX,
            BigDecimal originY,
            BigDecimal originZ) {}

    /**
     * BigDecimal 规范化为字符串。
     *
     * <p>必须做这一步:BigDecimal 的 toString() 保留标度,数值相等的 1.0 与 1.00
     * 会产生不同字符串,进而产生不同哈希。stripTrailingZeros() 去掉尾随零统一标度,
     * toPlainString() 避免大数/小数被写成科学计数法(1E+2)。
     */
    private String canonicalDecimal(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    /** 序列化为规范化 JSON。 */
    public String serialize(
            List<SemanticFeature> features,
            List<FeatureRelation> relations,
            SnapshotContext context) {

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", "1.0");
        root.put("revisionId", context.revisionId().toString());

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("pointCloudAssetId", context.pointCloudAssetId().toString());
        source.put("pointCloudSha256", context.pointCloudSha256());
        source.put("srid", context.srid());
        // origin 展开为三个标量,与契约 CoordinateOrigin 的 {srid,x,y,z} 形状一致。
        // 写成规范化字符串而不是原始 BigDecimal:标度差异(1.0 vs 1.00)不能影响哈希。
        Map<String, Object> origin = new LinkedHashMap<>();
        origin.put("x", canonicalDecimal(context.originX()));
        origin.put("y", canonicalDecimal(context.originY()));
        origin.put("z", canonicalDecimal(context.originZ()));
        source.put("origin", origin);
        root.put("source", source);

        // 按 id 排序:数据库返回顺序不保证稳定,不排序会让同样内容产生不同哈希
        root.put("features", features.stream()
                .sorted(Comparator.comparing(f -> f.getId().toString()))
                .map(this::featureToCanonicalMap)
                .toList());

        root.put("relations", relations.stream()
                .sorted(Comparator.comparing(r -> r.getId().toString()))
                .map(this::relationToCanonicalMap)
                .toList());

        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "快照序列化失败");
        }
    }

    private Map<String, Object> featureToCanonicalMap(SemanticFeature f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId().toString());
        m.put("featureType", f.getFeatureType());
        m.put("geometry", sortKeysDeep(f.getGeometry()));
        m.put("properties", sortKeysDeep(f.getProperties()));
        return m;
    }

    private Map<String, Object> relationToCanonicalMap(FeatureRelation r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId().toString());
        m.put("relationType", r.getRelationType());
        m.put("fromFeatureId", r.getFromFeatureId().toString());
        m.put("toFeatureId", r.getToFeatureId().toString());
        return m;
    }

    /**
     * 递归把所有 Map 换成 TreeMap(键字典序)。
     *
     * <p>只靠 ORDER_MAP_ENTRIES_BY_KEYS 不够——那个特性作用于序列化阶段,但
     * geometry/properties 是从数据库 TEXT 列反序列化出来的嵌套结构,里层 Map
     * 的迭代顺序取决于反序列化实现。显式递归排序保证不依赖 Jackson 的内部行为。
     */
    @SuppressWarnings("unchecked")
    private Object sortKeysDeep(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), sortKeysDeep(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            // 数组顺序是几何语义的一部分(折线顶点顺序),绝不能排序,只递归处理元素
            return list.stream().map(this::sortKeysDeep).toList();
        }
        return value;
    }

    /** 计算 sha256,返回 64 位小写十六进制。 */
    public String sha256(String canonicalJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 强制要求支持的算法,走到这里说明 JVM 有严重问题
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
```

- [ ] **Step 4:运行测试确认通过**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=SnapshotSerializerTest
```

预期:8 个测试全部通过。

若 `propertyKeyInsertionOrderDoesNotAffectOutput` 失败,说明 `sortKeysDeep` 没有覆盖到 `properties` 的顶层——检查 `featureToCanonicalMap` 是否对 `getProperties()` 调用了它。

- [ ] **Step 5:提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation
git commit -m "feat(studio-api): 快照规范化序列化与确定性 sha256"
```

---

### Task 4:实体与仓库层

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/RevisionSnapshotEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/RevisionSnapshotRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationRunEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationRunRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationIssueEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationIssueRepository.java`

**Interfaces:**
- Produces:
  - `RevisionSnapshotRepository extends CrudRepository<RevisionSnapshotEntity, UUID>`
  - `ValidationRunRepository extends CrudRepository<ValidationRunEntity, UUID>`,含 `List<ValidationRunEntity> findByRevisionIdOrderByStartedAtDesc(UUID revisionId)`
  - `ValidationIssueRepository extends CrudRepository<ValidationIssueEntity, UUID>`,含 `List<ValidationIssueEntity> findByValidationRunId(UUID validationRunId)`
  - 三个实体均实现 `Persistable<UUID>`,构造方式:无参构造器 → `isNew=true`;`@PersistenceCreator` 全参构造器 → `isNew=false`

- [ ] **Step 1:创建 RevisionSnapshotEntity**

```java
package com.hdmapstudio.studioapi.validation;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * revision_snapshot 表的实体映射(M2-1)。
 *
 * <p>主键由服务端生成(不是数据库默认值),必须实现 {@link Persistable} 显式声明
 * 新增 vs 更新——否则 Spring Data JDBC 会把首次插入误判为"已存在,应 UPDATE",
 * 导致数据静默丢失。M1-1/M1-2 已在 EditOperationEntity/SemanticFeatureEntity
 * 上踩过同一个坑。
 *
 * <p>本实体**只增不改**:快照是冻结的历史事实,没有任何合法的更新路径。因此
 * 不提供 setter 之外的修改语义,{@link PersistenceCreator} 构造器仅用于读取。
 */
@Table("revision_snapshot")
public class RevisionSnapshotEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String snapshotHash;
    private String content;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public RevisionSnapshotEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public RevisionSnapshotEntity(
            UUID id, UUID revisionId, String snapshotHash, String content, Instant createdAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.snapshotHash = snapshotHash;
        this.content = content;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getSnapshotHash() { return snapshotHash; }
    public void setSnapshotHash(String snapshotHash) { this.snapshotHash = snapshotHash; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() { return isNew; }
}
```

- [ ] **Step 2:创建 RevisionSnapshotRepository**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/** revision_snapshot 表的数据访问接口(Spring Data JDBC)。 */
public interface RevisionSnapshotRepository extends CrudRepository<RevisionSnapshotEntity, UUID> {}
```

- [ ] **Step 3:创建 ValidationRunEntity**

```java
package com.hdmapstudio.studioapi.validation;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * validation_run 表的实体映射(M2-1)。
 *
 * <p>与 RevisionSnapshotEntity 不同,本实体**会被更新**——M2-2 接上 Worker 后,
 * 校验完成时要把 status 从 RUNNING 改为 PASSED/BLOCKED/FAILED 并填 summary 与
 * finishedAt。通过 findById 查回来的实例走 {@link PersistenceCreator},
 * isNew 为 false,修改字段后 save() 会正确执行 UPDATE。
 *
 * <p>status 的四个取值语义见 V4 迁移注释;特别注意 BLOCKED(业务结论)与
 * FAILED(系统故障)不是同义词,不可互换。
 */
@Table("validation_run")
public class ValidationRunEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private UUID snapshotId;
    private String ruleSetVersion;
    private String status;
    private String summary;
    private Instant startedAt;
    private Instant finishedAt;

    @Transient private final boolean isNew;

    public ValidationRunEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ValidationRunEntity(
            UUID id,
            UUID revisionId,
            UUID snapshotId,
            String ruleSetVersion,
            String status,
            String summary,
            Instant startedAt,
            Instant finishedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.snapshotId = snapshotId;
        this.ruleSetVersion = ruleSetVersion;
        this.status = status;
        this.summary = summary;
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public UUID getSnapshotId() { return snapshotId; }
    public void setSnapshotId(UUID snapshotId) { this.snapshotId = snapshotId; }
    public String getRuleSetVersion() { return ruleSetVersion; }
    public void setRuleSetVersion(String ruleSetVersion) { this.ruleSetVersion = ruleSetVersion; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }

    @Override
    public boolean isNew() { return isNew; }
}
```

- [ ] **Step 4:创建 ValidationRunRepository**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * validation_run 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByRevisionIdOrderByStartedAtDesc} 供"这个草稿最近一次校验结果是什么"
 * 这类查询使用(M2-4 前端进入会话时需要恢复上次校验状态)。
 */
public interface ValidationRunRepository extends CrudRepository<ValidationRunEntity, UUID> {
    List<ValidationRunEntity> findByRevisionIdOrderByStartedAtDesc(UUID revisionId);
}
```

- [ ] **Step 5:创建 ValidationIssueEntity**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * validation_issue 表的实体映射(M2-1)。
 *
 * <p>anchor 三分量在数据库里是三个独立的 DOUBLE PRECISION 列,不是嵌套对象——
 * Spring Data JDBC 不支持无表嵌入对象的自动映射,拆成三列是最直接的方式;
 * 转成契约的 ValidationIssueAnchor 由 Service 层负责。
 *
 * <p>featureId 可空:INPUT-0xx 这类问题不属于任何单个对象。
 */
@Table("validation_issue")
public class ValidationIssueEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID validationRunId;
    private String code;
    private String severity;
    private String message;
    private UUID featureId;
    private double anchorX;
    private double anchorY;
    private double anchorZ;

    @Transient private final boolean isNew;

    public ValidationIssueEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ValidationIssueEntity(
            UUID id,
            UUID validationRunId,
            String code,
            String severity,
            String message,
            UUID featureId,
            double anchorX,
            double anchorY,
            double anchorZ) {
        this.id = id;
        this.validationRunId = validationRunId;
        this.code = code;
        this.severity = severity;
        this.message = message;
        this.featureId = featureId;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getValidationRunId() { return validationRunId; }
    public void setValidationRunId(UUID validationRunId) { this.validationRunId = validationRunId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public UUID getFeatureId() { return featureId; }
    public void setFeatureId(UUID featureId) { this.featureId = featureId; }
    public double getAnchorX() { return anchorX; }
    public void setAnchorX(double anchorX) { this.anchorX = anchorX; }
    public double getAnchorY() { return anchorY; }
    public void setAnchorY(double anchorY) { this.anchorY = anchorY; }
    public double getAnchorZ() { return anchorZ; }
    public void setAnchorZ(double anchorZ) { this.anchorZ = anchorZ; }

    @Override
    public boolean isNew() { return isNew; }
}
```

- [ ] **Step 6:创建 ValidationIssueRepository**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/** validation_issue 表的数据访问接口(Spring Data JDBC)。 */
public interface ValidationIssueRepository extends CrudRepository<ValidationIssueEntity, UUID> {
    List<ValidationIssueEntity> findByValidationRunId(UUID validationRunId);
}
```

- [ ] **Step 7:编译验证**

```bash
mvn -f services/studio-api/pom.xml test-compile
```

预期:BUILD SUCCESS。本步骤只验证编译,实体的行为由 Task 5 的集成测试覆盖。

- [ ] **Step 8:提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation
git commit -m "feat(studio-api): ValidationModule 实体与仓库层"
```

---

### Task 5:ValidationService 快照冻结 + ValidationController 端点

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationController.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java`

**Interfaces:**
- Consumes(以下签名均已核实存在于当前代码库):
  - `SnapshotSerializer.serialize(...)` / `.sha256(...)`(Task 3)
  - 三个 Repository(Task 4)
  - `SessionService.getSessionOrThrow(UUID sessionId)` → `MapSession`(M0-2)
  - `FeatureService.listFeatures(UUID revisionId)` / `.listRelations(UUID revisionId)`(M1-2)
  - `MapRevisionRepository.findBySessionId(UUID sessionId)` → `Optional<MapRevisionEntity>`(M1-1)
  - `PointCloudAssetRepository.findById(UUID)` → `Optional<PointCloudAssetEntity>`(M0-2)
- Produces:
  - `ValidationService.startValidation(UUID sessionId)` → `ValidationRun`
  - `ValidationService.getValidationRunOrThrow(UUID)` → `ValidationRun`
  - `ValidationService.listIssues(UUID validationRunId)` → `List<ValidationIssue>`
  - 常量 `ValidationService.RULE_SET_VERSION = "2026.1"`
  - `RevisionService.getRevisionEntityBySessionOrThrow(UUID sessionId)` → `MapRevisionEntity`(**本任务新增**,见 Step 3a)
  - `AssetService.getAssetOrThrow(UUID assetId)` → `PointCloudAsset`(**本任务新增**,见 Step 3b)

**已核实的契约字段形状**(不要凭记忆写):
- `MapSession`:`getId()` / `getProjectId()` / `getPointCloudAssetId()`(可为 null)/ `getStatus()` / `getCreatedAt()`
- `PointCloudAsset`:`getId()` / `getSha256()` / `getRawUri()` / `getManifestUri()` / `getSrid()`(顶层 Integer)/ `getOrigin()` / `getCapturedAt()` / `getCreatedAt()`
- `CoordinateOrigin`:`getSrid()` / `getX()` / `getY()` / `getZ()`(**四个独立标量,不是坐标数组**)

- [ ] **Step 1:先写失败的集成测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java`:

```java
package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ValidationModule 端到端集成测试(M2-1)。
 *
 * <p>本片只覆盖骨架:快照冻结、ValidationRun 创建与查询、权限边界。校验规则本身
 * 在 M2-2/M2-3 实现,因此这里创建出来的 run 一律停在 RUNNING。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ValidationApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RevisionSnapshotRepository snapshotRepository;

    @Test
    void startValidationFreezesSnapshotAndCreatesRunningRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.ruleSetVersion").value("2026.1"))
                .andExpect(jsonPath("$.snapshotHash").isNotEmpty())
                .andExpect(jsonPath("$.finishedAt").doesNotExist())
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode run = objectMapper.readTree(body);
        // 快照实际落库了,不是只算了个哈希
        assertThat(snapshotRepository.count()).isEqualTo(1L);
        assertThat(run.get("snapshotHash").asText()).hasSize(64);
    }

    @Test
    void identicalDraftContentProducesIdenticalSnapshotHash() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String first = startValidationAndReadHash(sessionId, editorToken);
        String second = startValidationAndReadHash(sessionId, editorToken);

        // 草稿内容没变,两次冻结必须得到同一个哈希——这是哈希链可信的前提
        assertThat(first).isEqualTo(second);
    }

    @Test
    void getValidationRunReturnsPersistedRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId))
                .andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void listIssuesReturnsEmptyListForFreshRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void unknownValidationRunReturns404WithValidationRunNotFound() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/validation-runs/{id}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("VALIDATION_RUN_NOT_FOUND"));
    }

    @Test
    void reviewerCanReadButCannotStartValidation() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        String runId = startValidationAndReadId(sessionId, editorToken);

        // 读:允许
        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());

        // 写:拒绝
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void noTokenIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/validation-runs/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    private String startValidationAndReadHash(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("snapshotHash").asText();
    }

    private String startValidationAndReadId(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("id").asText();
    }

    private String startValidationRaw(String sessionId, String token) throws Exception {
        return mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }
}
```

先读 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/SessionFixtures.java` 与 `JwtTestSupport.java`,确认方法签名与上面一致;若不一致,以实际签名为准调整测试,不要改动这两个工具类。

- [ ] **Step 2:运行测试确认失败**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=ValidationApiIntegrationTest
```

预期:编译失败或 404——`ValidationService`/`ValidationController` 不存在。

- [ ] **Step 3a:在 RevisionService 补一个按会话查草稿实体的只读方法**

`RevisionService` 当前只有 `getRevisionOrThrow(UUID revisionId)`(按草稿 id 查,返回契约模型 `MapRevision`),没有"按 sessionId 查"的公开方法。`ValidationService` 需要按 sessionId 拿到 revisionId,且**不能直连 repository**——M0-3 评审已记录"复用 Service 单入口"的约定。

在 `RevisionService.java` 中新增(放在既有的 `getRevisionOrThrow` 附近):

```java
    /**
     * 按会话 id 读取草稿实体(只读,不加行锁)。
     *
     * <p>与 {@link #getRevisionOrThrow(UUID)} 的区别:那个按草稿 id 查、返回契约模型;
     * 这个按会话 id 查、返回实体,供同进程内的其他 Service(M2 ValidationModule)
     * 拿 revisionId 与 version。只读路径不需要 FOR UPDATE 行锁。
     */
    public MapRevisionEntity getRevisionEntityBySessionOrThrow(UUID sessionId) {
        return revisionRepository
                .findBySessionId(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.REVISION_NOT_FOUND,
                        HttpStatus.NOT_FOUND,
                        "会话尚未创建草稿"));
    }
```

先确认 `RevisionService` 里注入的 repository 字段名(应为 `revisionRepository`)与 `ApiException`/`ErrorCode`/`HttpStatus` 的 import 是否已存在,缺则补。

- [ ] **Step 3b:在 AssetService 补一个按 id 读资产的方法**

`AssetService` 当前没有公开的"按 id 读资产并返回契约模型"方法,但**已有两个可直接复用的成员**(已核实):

- `PointCloudAssetEntity findByIdOrThrow(UUID assetId)`——包级可见,不存在时抛 `ASSET_NOT_FOUND`
- `private PointCloudAsset toApiModel(PointCloudAssetEntity entity)`——实体转契约模型

在 `AssetService.java` 中新增一个公开方法组合这两者(放在 `updateManifestUri` 附近):

```java
    /**
     * 按 ID 读取点云资产(契约模型)。
     *
     * <p>与包级可见的 {@link #findByIdOrThrow(UUID)} 的区别:那个返回实体、供本包内部
     * 使用;这个返回契约模型、供跨包调用方(M2 ValidationModule 冻结快照时需要
     * sha256 与坐标基准)使用,避免调用方直连 repository 绕过 Service 单入口约定。
     */
    public PointCloudAsset getAssetOrThrow(UUID assetId) {
        return toApiModel(findByIdOrThrow(assetId));
    }
```

- [ ] **Step 3c:实现 ValidationService**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`:

```java
package com.hdmapstudio.studioapi.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.ValidationIssue;
import com.hdmapstudio.studioapi.contracts.ValidationIssueAnchor;
import com.hdmapstudio.studioapi.contracts.ValidationRun;
import com.hdmapstudio.studioapi.contracts.ValidationSummary;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.feature.FeatureService;
import com.hdmapstudio.studioapi.revision.MapRevisionEntity;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ValidationModule 业务服务(M2-1 骨架)。
 *
 * <p>本片只实现"冻结快照 + 创建 ValidationRun"这条链路,**不跑任何校验规则、
 * 不调用 map-worker**——创建出来的 run 停在 RUNNING,由 M2-2 接上 Worker 调用
 * 并回写终态。
 *
 * <p>{@link #startValidation} 是 {@code @Transactional} 的:读取草稿对象、序列化、
 * 写快照、建 run 必须在同一个事务里完成。若中途失败,不能留下"有快照没有 run"或
 * "run 指向不存在快照"的中间状态。
 *
 * <p>本服务不做任何几何计算——那是 map-worker 的职责(见设计规格"架构"节)。
 */
@Service
public class ValidationService {

    /** 规则集版本。规则变更时递增,写进 ValidationRun 与包清单,保证结论可追溯。 */
    public static final String RULE_SET_VERSION = "2026.1";

    private static final String STATUS_RUNNING = "RUNNING";

    private final SessionService sessionService;
    private final RevisionService revisionService;
    private final FeatureService featureService;
    private final AssetService assetService;
    private final SnapshotSerializer snapshotSerializer;
    private final RevisionSnapshotRepository snapshotRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationIssueRepository issueRepository;
    private final ObjectMapper objectMapper;

    public ValidationService(
            SessionService sessionService,
            RevisionService revisionService,
            FeatureService featureService,
            AssetService assetService,
            SnapshotSerializer snapshotSerializer,
            RevisionSnapshotRepository snapshotRepository,
            ValidationRunRepository runRepository,
            ValidationIssueRepository issueRepository,
            ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.revisionService = revisionService;
        this.featureService = featureService;
        this.assetService = assetService;
        this.snapshotSerializer = snapshotSerializer;
        this.snapshotRepository = snapshotRepository;
        this.runRepository = runRepository;
        this.issueRepository = issueRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 冻结当前草稿快照并创建校验运行。
     *
     * <p>用户在校验期间继续编辑草稿不会影响本次运行的结论——Worker 读的是冻结内容。
     */
    @Transactional
    public ValidationRun startValidation(UUID sessionId) {
        MapSession session = sessionService.getSessionOrThrow(sessionId);
        // 返回的是实体(Step 3a 新增的方法),取 getId() 得到 revisionId
        MapRevisionEntity revision = revisionService.getRevisionEntityBySessionOrThrow(sessionId);

        UUID assetId = session.getPointCloudAssetId();
        if (assetId == null) {
            throw new ApiException(
                    ErrorCode.ASSET_INCOMPLETE,
                    HttpStatus.CONFLICT,
                    "会话尚未绑定点云资产,无法冻结快照");
        }
        PointCloudAsset asset = assetService.getAssetOrThrow(assetId);

        // origin 是 {srid,x,y,z} 四标量(已核实契约),不是坐标数组
        var origin = asset.getOrigin();
        var context = new SnapshotSerializer.SnapshotContext(
                revision.getId(),
                assetId,
                asset.getSha256(),
                asset.getSrid(),
                origin == null ? null : origin.getX(),
                origin == null ? null : origin.getY(),
                origin == null ? null : origin.getZ());

        String canonicalJson = snapshotSerializer.serialize(
                featureService.listFeatures(revision.getId()),
                featureService.listRelations(revision.getId()),
                context);
        String snapshotHash = snapshotSerializer.sha256(canonicalJson);

        RevisionSnapshotEntity snapshot = new RevisionSnapshotEntity();
        snapshot.setId(UUID.randomUUID());
        snapshot.setRevisionId(revision.getId());
        snapshot.setSnapshotHash(snapshotHash);
        snapshot.setContent(canonicalJson);
        snapshot.setCreatedAt(Instant.now());
        snapshotRepository.save(snapshot);

        ValidationRunEntity run = new ValidationRunEntity();
        run.setId(UUID.randomUUID());
        run.setRevisionId(revision.getId());
        run.setSnapshotId(snapshot.getId());
        run.setRuleSetVersion(RULE_SET_VERSION);
        run.setStatus(STATUS_RUNNING);
        run.setStartedAt(Instant.now());
        runRepository.save(run);

        return toApiModel(run, snapshotHash);
    }

    public ValidationRun getValidationRunOrThrow(UUID validationRunId) {
        ValidationRunEntity run = runRepository.findById(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND,
                        HttpStatus.NOT_FOUND,
                        "校验运行不存在"));
        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND,
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));
        return toApiModel(run, snapshot.getSnapshotHash());
    }

    public List<ValidationIssue> listIssues(UUID validationRunId) {
        getValidationRunOrThrow(validationRunId); // 不存在则 404
        return issueRepository.findByValidationRunId(validationRunId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private ValidationRun toApiModel(ValidationRunEntity entity, String snapshotHash) {
        ValidationRun model = new ValidationRun();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setSnapshotHash(snapshotHash);
        model.setRuleSetVersion(entity.getRuleSetVersion());
        model.setStatus(ValidationRun.StatusEnum.fromValue(entity.getStatus()));
        model.setStartedAt(entity.getStartedAt().atOffset(ZoneOffset.UTC));
        if (entity.getFinishedAt() != null) {
            model.setFinishedAt(entity.getFinishedAt().atOffset(ZoneOffset.UTC));
        }
        if (entity.getSummary() != null) {
            model.setSummary(readSummary(entity.getSummary()));
        }
        return model;
    }

    private ValidationSummary readSummary(String json) {
        try {
            return objectMapper.readValue(json, ValidationSummary.class);
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "摘要反序列化失败");
        }
    }

    private ValidationIssue toApiModel(ValidationIssueEntity entity) {
        ValidationIssueAnchor anchor = new ValidationIssueAnchor();
        anchor.setX(entity.getAnchorX());
        anchor.setY(entity.getAnchorY());
        anchor.setZ(entity.getAnchorZ());

        ValidationIssue model = new ValidationIssue();
        model.setId(entity.getId());
        model.setValidationRunId(entity.getValidationRunId());
        model.setCode(entity.getCode());
        model.setSeverity(ValidationIssue.SeverityEnum.fromValue(entity.getSeverity()));
        model.setMessage(entity.getMessage());
        model.setFeatureId(entity.getFeatureId());
        model.setAnchor(anchor);
        return model;
    }
}
```

**实现者注意**:上面对 `SessionService`/`RevisionService`/`AssetService` 的方法调用是按预期签名写的。实际方法名可能不同(例如 `getRevisionBySessionOrThrow` 在 M1-1 里可能叫别的名字,或者只能通过 `acquireOrRenewLock` 拿到 revisionId)。**先读这三个 Service 的公开方法**,用实际存在的方法达成同样目的;如果确实没有"按 sessionId 查 revision"的现成方法,在 `RevisionService` 里补一个只读的 `getRevisionBySessionOrThrow(UUID sessionId)`,复用它已有的 `revisionRepository` 查询,不要在 ValidationService 里直连 repository(违反 M0-3 已记录的"复用 Service 单入口"约定)。同理,`PointCloudAsset` 的坐标基准字段名以契约实际生成的为准。

- [ ] **Step 4:实现 ValidationController**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationController.java`:

```java
package com.hdmapstudio.studioapi.validation;

import com.hdmapstudio.studioapi.contracts.ValidationIssue;
import com.hdmapstudio.studioapi.contracts.ValidationRun;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ValidationModule HTTP 端点(M2-1)。
 *
 * <p>角色矩阵与 RevisionModule 一致:写(发起校验)只有 MAP_EDITOR,
 * 读(查运行状态/问题列表)对审核与交付角色开放——他们需要看质量结论,
 * 但改不了任何判定(CLAUDE.md 模块边界:前端不改校验结果)。
 */
@RestController
@RequestMapping("/api/v1")
public class ValidationController {

    private final ValidationService validationService;

    public ValidationController(ValidationService validationService) {
        this.validationService = validationService;
    }

    /** 冻结当前草稿快照并创建校验运行。 */
    @PostMapping("/map-sessions/{sessionId}/revision/validate")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public ValidationRun startValidation(@PathVariable UUID sessionId) {
        return validationService.startValidation(sessionId);
    }

    /** 读取校验运行状态与摘要。 */
    @GetMapping("/validation-runs/{validationRunId}")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ValidationRun getValidationRun(@PathVariable UUID validationRunId) {
        return validationService.getValidationRunOrThrow(validationRunId);
    }

    /** 列出校验运行的全部问题。 */
    @GetMapping("/validation-runs/{validationRunId}/issues")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public List<ValidationIssue> listIssues(@PathVariable UUID validationRunId) {
        return validationService.listIssues(validationRunId);
    }
}
```

- [ ] **Step 5:运行集成测试**

```bash
mvn -f services/studio-api/pom.xml test -Dtest=ValidationApiIntegrationTest
```

预期:7 个测试全部通过。

若 `identicalDraftContentProducesIdenticalSnapshotHash` 失败,先检查 `SnapshotContext` 里是否混入了随时间变化的字段(如 `Instant.now()`)——快照内容不能包含时间戳,否则同内容不同哈希。

- [ ] **Step 6:跑全量测试确认无回归**

```bash
mvn -f services/studio-api/pom.xml test
```

预期:BUILD SUCCESS,在 M1 的 102 个测试基础上新增本片的测试,零失败。

- [ ] **Step 7:提交**

```bash
git add services/studio-api/src
git commit -m "feat(studio-api): ValidationService 快照冻结与 ValidationController 三端点"
```

---

### Task 6:CORS 扩展与文档收尾

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/CorsConfig.java`(仅在需要时)
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/security/CorsConfigTest.java`
- Modify: `docs/implementation-status.md`

**Interfaces:**
- Consumes:Task 1-5 的全部产出
- Produces:无新接口,本任务是收尾

- [ ] **Step 1:检查 CORS 是否需要扩展**

```bash
cat services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/CorsConfig.java
```

M1-3A 已把 `allowedMethods` 扩为 `[GET,POST,DELETE]`、`allowedHeaders` 加入 `X-Lock-Token`。本片新增的三个端点只用 GET/POST,且不需要新的自定义请求头,**预期无需改动**。

若确认无需改动,跳到 Step 3;若发现缺口,补上并在 `CorsConfigTest` 加一条预检回归用例(参照文件里 M1-3A 新增的两条用例写法)。

- [ ] **Step 2:(仅当 Step 1 发现缺口时)补 CORS 与回归用例**

按 `CorsConfigTest` 现有用例的写法,针对新端点补一条 `OPTIONS` 预检断言。

- [ ] **Step 3:更新 implementation-status.md**

在 `docs/implementation-status.md` 的里程碑总览表中,`M2 | 质量与 Lanelet2 闭环 | 🔒 锁定` 那一行**之前**插入:

```markdown
| M2-1 | 契约扩展 + V4 迁移 + ValidationModule 骨架(快照冻结、状态机、端点) | ✅ 完成(契约新增 ValidationRun/ValidationIssue + 四个错误码,V4 建三表,快照规范化序列化确定性哈希,三端点权限边界已测) |
```

并在文件末尾"启动方式"章节**之前**新增一节:

```markdown
## M2-1:契约扩展 + V4 迁移 + ValidationModule 骨架

**范围**:M2 的后端地基——冻结草稿快照、创建 ValidationRun、查询运行状态与问题列表。
**本片不实现任何校验规则、不调用 map-worker**,创建出来的 run 停在 `RUNNING`,由 M2-2 接上 Worker 回写终态。

设计规格:[docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md)
实施计划:[docs/superpowers/plans/2026-08-23-m2-1-validation-module.md](superpowers/plans/2026-08-23-m2-1-validation-module.md)

### 产出物

- **契约扩展**:`ValidationRun`/`ValidationIssue`/`ValidationIssueAnchor`/`ValidationSummary` schema;`VALIDATION_RUN_NOT_FOUND`/`VALIDATION_NOT_PASSED`/`BUILD_FAILED`/`SNAPSHOT_NOT_FOUND` 四个错误码;三个端点。
- **V4 迁移**:`revision_snapshot`(不可变,只增不改)+ `validation_run` + `validation_issue`。`map_package` 表留给 M2-6,不预先建空表。
- **`SnapshotSerializer`**:规范化 JSON 序列化(对象按 id 排序、JSON 键递归字典序、数组顺序保留)+ 确定性 sha256。这是哈希链的地基。
- **实体与仓库层**:三个实体均实现 `Persistable<UUID>`(客户端/服务端生成主键必须显式声明新增 vs 更新,否则 Spring Data JDBC 会把首次插入误判为 UPDATE)。
- **`ValidationService`/`ValidationController`**:快照冻结在单事务内完成;读端点对审核/交付/Worker 角色开放,写端点仅 MAP_EDITOR。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → 全量通过,无回归
- 关键断言:同内容草稿两次冻结产出相同 `snapshotHash`;快照实际落库(不是只算哈希);未知 runId 返回 `VALIDATION_RUN_NOT_FOUND`;MAP_REVIEWER 能读不能写

### 交接契约(M2-2 固定接口)

- `revision_snapshot.content` 是 map-worker 的唯一输入来源;Worker 不查数据库,由 studio-api 把这份 JSON 传过去。
- `ValidationService.RULE_SET_VERSION = "2026.1"` 是规则集版本的唯一定义点。
- `ValidationRun.status` 的 `BLOCKED`(业务结论,有阻塞项)与 `FAILED`(系统故障,Worker 崩溃/超时)语义不同,M2-2 回写终态时不可混用。
- 快照 JSON 的 `source` 段已携带 `pointCloudSha256`/`srid`/`origin`,M2-2 的 INPUT-0xx 规则直接从快照读,不必回查 studio-api。
```

- [ ] **Step 4:跑全量测试与 bootstrap**

```bash
mvn -f services/studio-api/pom.xml test && pnpm run bootstrap
```

预期:两者都成功。

- [ ] **Step 5:提交**

```bash
git add docs/implementation-status.md services/studio-api/src
git commit -m "docs: 更新实现状态,记录 M2-1 完成"
```

---

## Self-Review Notes

**Spec 覆盖核对**(对照设计规格各节):

| 规格要求 | 覆盖任务 |
|---|---|
| 契约新增 ValidationRun/ValidationIssue/四个错误码/三端点 | Task 1 |
| V4 迁移三张表 | Task 2 |
| 快照冻结 + 规范化 JSON + 确定性哈希 | Task 3 + Task 5 |
| `ValidationRun` 状态机(本片只到 RUNNING) | Task 4 + Task 5 |
| 权限边界(写=MAP_EDITOR,读=四角色) | Task 5 |
| 全局约束"规则集版本 2026.1" | Task 5 常量 |
| 全局约束"两个 FAILED 语义区分" | Task 2 迁移注释 + Task 4 实体注释 |
| 全局约束"Persistable 模式" | Task 4 |
| 全局约束"JSON 存 TEXT 不建 PostGIS 列" | Task 2 |

**本片不覆盖(按规格属于后续子阶段)**:map-worker 服务、任何校验规则、`map_package` 表与 PackageModule、前端 validation-panel。这些分别在 M2-2 至 M2-6。

**写计划过程中核实并修正的四处**(全部对照真实代码验证过,不是推测):

1. `RevisionService` **没有**按 sessionId 查草稿的公开方法 → Task 5 Step 3a 明确要求新增 `getRevisionEntityBySessionOrThrow`,复用已存在的 `MapRevisionRepository.findBySessionId`。
2. `AssetService` **没有**公开的按 id 读资产方法,但有包级 `findByIdOrThrow` 与私有 `toApiModel` → Step 3b 改为组合这两个已有成员,不重新实现查询。
3. `CoordinateOrigin` 的形状是 `{srid, x, y, z}` 四个标量,**不是**坐标数组 → `SnapshotContext` 相应改为三个独立字段。
4. **x/y/z 的 Java 类型是 `BigDecimal` 而非 `Double`** → 这是本次核实发现的真实哈希风险:`BigDecimal.toString()` 保留标度,`1.0` 与 `1.00` 数值相等但字符串不同,不规范化会让同一份草稿产生不同哈希、直接击穿哈希链。已加 `canonicalDecimal()`(`stripTrailingZeros().toPlainString()`)与专门的回归测试 `bigDecimalScaleDoesNotAffectHash`。

**留给实现者的判断点**(有明确指引,不是占位符):Task 5 中 `ValidationSummary` 的反序列化假设 openapi-generator 产出的类可被 Jackson 直接读取。若生成类缺少无参构造器或 setter 命名不同,以生成代码为准调整 `readSummary`,不要改契约迁就实现。本片实际上不会写入 summary(run 停在 RUNNING),这条路径要到 M2-2 才被真正触发。
