# M2-6 PackageModule Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 studio-api 新建 PackageModule,把已通过校验的 ValidationRun 接到 map-worker 的 `/internal/build`,产出未签名候选包(MapPackage),完成哈希链闭环第 4 环。

**Architecture:** 复刻 ValidationModule(M2-1~M2-4)的成熟范式——`MapWorkerClient` 扩展一个 `build()` 方法(同一套 traceId 透传 + 三层异常转译);`PackageService` 平行于 `ValidationService`,独立注入依赖,不产生模块间依赖;单方法单事务(无需 ValidationService 那样的 TX1/TX2 两段式,因为 MapPackage 没有"先占位再回填"的需求)。`map_package` 表用唯一索引 `validation_run_id` 天然承载幂等语义。

**Tech Stack:** Spring Boot 3.3.4、Java 21、Spring Data JDBC(非 JPA)、PostgreSQL 16、Flyway、openapi-generator-maven-plugin 7.8.0(生成 Java DTO/Controller 接口)、JUnit 5 + AssertJ + Mockito + Testcontainers。

**Spec:** `docs/superpowers/specs/2026-08-24-m2-6-package-module-design.md`

## Global Constraints

- **哈希链不变量**:`map_package.point_cloud_sha256` 必须等于构建时刻 `PointCloudAsset.sha256`;`lanelet2_sha256` 来自 map-worker 响应,不得自行计算或篡改。
- **status 只有两态**:`READY`(成功)/ `FAILED`(map-worker 返回非空 issues,业务失败)。系统故障(网络/超时/5xx/反序列化失败)**不落库**,直接向上抛异常。
- **幂等**:`validation_run_id` 唯一索引;`build()` 先查后建,命中已有记录(无论 READY 还是 FAILED)直接返回,不重新调 map-worker。
- **JSON 列用 TEXT,不用 JSONB**:Spring Data JDBC 无内置 JSONB 类型转换,`issues_json` 列存 Jackson 序列化后的字符串(同 `validation_run.summary` 既有约定)。
- **PackageService 不依赖 ValidationService**:自己注入 `RevisionSnapshotRepository`/`AssetService`/`ManifestService`,独立实现快照与包围盒读取逻辑。
- **BuildRequest/BuildResponse 内部 record 独立定义**:不复用 `MapWorkerRequest`/`MapWorkerResponse` 的 `PointCloudMeta`/`Issue`/`Anchor`。
- **traceId 透传**:`MapWorkerClient.build()` 与 `validate()` 同构,从 `MDC.get("traceId")` 取值作 `X-Trace-Id` 请求头,缺失则生成随机 UUID。
- **角色矩阵**:写(`POST .../build`)仅 `MAP_EDITOR`;读(`GET .../package`)开放 `MAP_EDITOR`/`MAP_REVIEWER`/`DEPLOYMENT_MANAGER`/`SYSTEM_WORKER`。
- **M2-6 范围裁剪**:不含 `signature`/`approved_by`/`approved_at` 列(留 M3 用 `ALTER TABLE` 追加);不做 Autoware 实际加载检查。
- **openapi 生成是构建期自动步骤**:改 `packages/contracts/openapi/studio-api.yaml` 后,`mvn test`/`mvn compile` 在 `generate-sources` 阶段自动重新生成 `services/studio-api/target/generated-sources/openapi/...` 下的 Java 类,不需要手动跑生成脚本。

---

### Task 1: openapi 契约 + Flyway V5 迁移

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`(新增 `MapPackage`/`MapPackageIssue` schema + 两个 path + `ErrorCode` 枚举追加 `MAP_PACKAGE_NOT_FOUND`)
- Create: `services/studio-api/src/main/resources/db/migration/V5__package_module.sql`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`(追加冒烟断言)

**Interfaces:**
- Produces: openapi-generator 生成的 `com.hdmapstudio.studioapi.contracts.MapPackage`(pojo,含 `getId()`/`setValidationRunId(UUID)`/`setStatus(StatusEnum)`/`setOsmObjectKey(String)`/`setLanelet2Sha256(String)`/`setPointCloudSha256(String)`/`setRuleSetVersion(String)`/`setIssues(List<MapPackageIssue>)`/`setCreatedAt(OffsetDateTime)`,内部枚举 `MapPackage.StatusEnum{READY, FAILED}`);`com.hdmapstudio.studioapi.contracts.MapPackageIssue`(`code`/`severity`/`message`);`com.hdmapstudio.studioapi.contracts.ErrorCode.MAP_PACKAGE_NOT_FOUND`。数据库表 `map_package`(见下方 DDL)供 Task 3 的 `MapPackageEntity` 映射。

- [ ] **Step 1: 在 openapi yaml 追加 ErrorCode 枚举值**

打开 `packages/contracts/openapi/studio-api.yaml`,定位第 542-564 行的 `ErrorCode` 枚举块(末尾是 `- INTERNAL_ERROR`)。`VALIDATION_NOT_PASSED` 已存在(第 561 行),M2-6 直接复用它作为"ValidationRun 不是 PASSED 状态"的错误码,**不新增重复值**。只需追加一个新值 `MAP_PACKAGE_NOT_FOUND`:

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
        - VALIDATION_RUN_NOT_FOUND
        - VALIDATION_NOT_PASSED
        - BUILD_FAILED
        - SNAPSHOT_NOT_FOUND
        - MAP_PACKAGE_NOT_FOUND
        - INTERNAL_ERROR
```

- [ ] **Step 2: 追加 MapPackageIssue 与 MapPackage schema**

在同一文件 `components.schemas` 下,`ValidationIssue` schema 定义之后(约第 989 行之后,找到该 schema 块结尾的空行)追加:

```yaml
    MapPackageIssue:
      type: object
      required: [code, severity, message]
      properties:
        code:
          type: string
        severity:
          type: string
          enum: [BLOCKING]
          description: LL2-4xx 构建期问题恒为 BLOCKING,无 WARNING 语义
        message:
          type: string

    MapPackage:
      type: object
      required: [id, validationRunId, revisionId, status, pointCloudSha256, ruleSetVersion, createdAt]
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        validationRunId:
          type: string
          format: uuid
        revisionId:
          type: string
          format: uuid
        status:
          type: string
          enum: [READY, FAILED]
          description: >
            READY=构建成功,osmObjectKey/lanelet2Sha256 非空;
            FAILED=map-worker 返回非空 issues(LL2-4xx 业务失败),osmObjectKey/lanelet2Sha256 为 null。
            系统故障(map-worker 不可达/超时)不产生 MapPackage 记录,不是本枚举的第三态。
        osmObjectKey:
          type: string
          nullable: true
          description: s3:// 对象键,FAILED 时为 null
        lanelet2Sha256:
          type: string
          nullable: true
        pointCloudSha256:
          type: string
          description: 哈希链一环,构建时刻 PointCloudAsset.sha256 的快照值
        ruleSetVersion:
          type: string
        issues:
          type: array
          items:
            $ref: "#/components/schemas/MapPackageIssue"
          description: LL2-4xx 问题列表,status=READY 时为空数组
        createdAt:
          type: string
          format: date-time
          readOnly: true
```

- [ ] **Step 3: 追加两个 path**

在 `paths` 顶层块下,`/validation-runs/{validationRunId}/issues` path 定义之后(约第 439-460 行之间,找到该 path 块结尾)追加:

```yaml
  /validation-runs/{validationRunId}/build:
    post:
      operationId: buildMapPackage
      summary: 对已通过校验的运行触发构建,产出候选包
      security:
        - bearerAuth: [MAP_EDITOR]
      parameters:
        - name: validationRunId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 候选包(READY 或 FAILED)
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapPackage"
        "400":
          description: ValidationRun 不是 PASSED 状态
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ApiError"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /validation-runs/{validationRunId}/package:
    get:
      operationId: getMapPackage
      summary: 查询校验运行对应的候选包
      security:
        - bearerAuth: [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - name: validationRunId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 候选包详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapPackage"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
```

- [ ] **Step 4: 建 Flyway V5 迁移**

Create `services/studio-api/src/main/resources/db/migration/V5__package_module.sql`:

```sql
-- map_package:一次构建产出的候选包(未签名,签名/审批见 M3)。
--
-- status 语义(仅两态,与 validation_run 的四态不同):
--   READY   构建成功,osm_object_key/lanelet2_sha256 非空
--   FAILED  map-worker 返回非空 issues(LL2-4xx 业务失败),osm_object_key/lanelet2_sha256 为 NULL
-- 系统故障(map-worker 不可达/超时/5xx)不落此表——PackageService 直接向上抛异常,
-- 允许调用方重试;幂等检查(下方唯一索引)天然覆盖这种重试场景。
CREATE TABLE map_package (
    id UUID PRIMARY KEY,
    validation_run_id UUID NOT NULL REFERENCES validation_run (id),
    revision_id UUID NOT NULL REFERENCES map_revision (id),        -- 冗余存,避免每次查询 join validation_run
    point_cloud_asset_id UUID NOT NULL REFERENCES point_cloud_asset (id),
    status TEXT NOT NULL,
    osm_object_key TEXT,                  -- s3://lanelet2/{runId}/{snapId}.osm,FAILED 时 NULL
    lanelet2_sha256 TEXT,                 -- FAILED 时 NULL
    point_cloud_sha256 TEXT NOT NULL,     -- 从 PointCloudAsset 复制,构建时刻快照值,哈希链一环
    rule_set_version TEXT NOT NULL,       -- 从 ValidationRun 复制,避免 join
    issues_json TEXT,                     -- LL2-4xx issue 列表 JSON(TEXT 列,同 V4 既有约定,非 JSONB);READY 时为 NULL
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 幂等约束核心:一个 ValidationRun 最多一条候选包记录。
-- 重复构建请求先查这条唯一索引命中的行直接返回,不重新调 map-worker。
CREATE UNIQUE INDEX idx_map_package_validation_run ON map_package (validation_run_id);
```

- [ ] **Step 5: 编译触发 openapi 代码生成,验证生成的类可用**

Run: `cd services/studio-api && mvn -q compile`
Expected: 编译成功,无 openapi-generator 报错。生成的类位于 `target/generated-sources/openapi/src/main/java/com/hdmapstudio/studioapi/contracts/MapPackage.java` 和 `MapPackageIssue.java`。用以下命令确认生成物存在:

Run: `ls services/studio-api/target/generated-sources/openapi/src/main/java/com/hdmapstudio/studioapi/contracts/MapPackage.java services/studio-api/target/generated-sources/openapi/src/main/java/com/hdmapstudio/studioapi/contracts/MapPackageIssue.java`
Expected: 两个文件都存在(无 "No such file" 报错)。

- [ ] **Step 6: 追加冒烟测试断言**

打开 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java`,查看现有测试对 `ValidationRun`/`ValidationIssue` 之类生成类的断言写法,依样追加一个方法(若该文件已有形如 `newInstanceCompiles()` 或类似的每个 schema 一个断言的方法,照抄该风格;若该文件用循环反射校验所有 schema 存在,则本步骤确认 `MapPackage`/`MapPackageIssue` 自动被覆盖,无需手写新方法,直接进入下一步):

```java
@Test
void mapPackageModelCompilesAndRoundTrips() {
    var pkg = new MapPackage();
    pkg.setId(UUID.randomUUID());
    pkg.setValidationRunId(UUID.randomUUID());
    pkg.setRevisionId(UUID.randomUUID());
    pkg.setStatus(MapPackage.StatusEnum.READY);
    pkg.setOsmObjectKey("s3://lanelet2/run-1/snap-1.osm");
    pkg.setLanelet2Sha256("a".repeat(64));
    pkg.setPointCloudSha256("b".repeat(64));
    pkg.setRuleSetVersion("2026.1");
    pkg.setIssues(List.of());
    pkg.setCreatedAt(OffsetDateTime.now());

    assertThat(pkg.getStatus()).isEqualTo(MapPackage.StatusEnum.READY);
    assertThat(pkg.getIssues()).isEmpty();
}
```

若需要,在文件顶部追加 import:`import com.hdmapstudio.studioapi.contracts.MapPackage;`、`import java.time.OffsetDateTime;`、`import java.util.List;`、`import java.util.UUID;`、`import static org.assertj.core.api.Assertions.assertThat;`(检查是否已存在,避免重复 import)。

- [ ] **Step 7: 运行冒烟测试确认通过**

Run: `cd services/studio-api && mvn -q test -Dtest=GeneratedContractsSmokeTest`
Expected: BUILD SUCCESS,测试通过。

- [ ] **Step 8: 提交**

```bash
git add packages/contracts/openapi/studio-api.yaml services/studio-api/src/main/resources/db/migration/V5__package_module.sql services/studio-api/src/test/java/com/hdmapstudio/studioapi/contracts/GeneratedContractsSmokeTest.java
git commit -m "feat(contracts): MapPackage openapi 契约 + V5 迁移(M2-6 Task 1)"
```

---

### Task 2: MapWorkerClient 扩展 build() + BuildRequest/BuildResponse

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildRequest.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildResponse.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerClient.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java`

**Interfaces:**
- Consumes: 无(本任务只依赖 map-worker `/internal/build` 契约,已在 M2-5 交付)。
- Produces: `MapWorkerClient.build(BuildRequest) -> BuildResponse`,供 Task 4 的 `PackageService` 调用。`BuildRequest(UUID snapshotId, String snapshotContent, BuildRequest.PointCloudMeta pointCloudMeta, UUID validationRunId)`。`BuildResponse(String osmObjectKey, String lanelet2Sha256, List<BuildResponse.Issue> issues)`,含 `hasIssues() -> boolean`。

- [ ] **Step 1: 写 BuildRequest record**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildRequest.java`:

```java
package com.hdmapstudio.studioapi.validation;

import java.util.UUID;

/**
 * 内部契约 POST /internal/build 请求(map-worker M2-5 交付)。
 *
 * <p>内部 record 独立定义,不复用 {@link MapWorkerRequest} 的同名类型——两组
 * record 结构相同但语义上属于不同契约(validate vs build),跨引用会让本类
 * 隐式依赖 MapWorkerRequest 的存在,未来任一方新增字段会互相干扰(设计规格裁决 R6)。
 */
public record BuildRequest(
        UUID snapshotId,
        String snapshotContent,
        PointCloudMeta pointCloudMeta,
        UUID validationRunId) {

    public record PointCloudMeta(int srid, Origin origin, String sha256, BoundingBox boundingBox) {}
    public record Origin(double x, double y, double z) {}
    public record BoundingBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}
}
```

- [ ] **Step 2: 写 BuildResponse record**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildResponse.java`:

```java
package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/build 响应(map-worker M2-5 交付)。 */
public record BuildResponse(String osmObjectKey, String lanelet2Sha256, List<Issue> issues) {

    public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {}
    public record Anchor(double x, double y, double z) {}

    /** 是否存在构建失败问题(LL2-4xx 恒为 BLOCKING,非空即失败,决定 MapPackage.status 是 READY 还是 FAILED)。 */
    public boolean hasIssues() {
        return issues != null && !issues.isEmpty();
    }
}
```

- [ ] **Step 3: 写失败测试(MapWorkerClient.build)**

打开 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java`,在现有 `validate_*` 测试方法之后追加以下方法(复用文件顶部已有的 `server`/`client`/`clearMdc` 字段与方法,不重复定义):

```java
    private BuildRequest sampleBuildRequest() {
        var meta = new BuildRequest.PointCloudMeta(
                4547, new BuildRequest.Origin(0, 0, 0), "abc123",
                new BuildRequest.BoundingBox(-100, -100, 0, 100, 100, 50));
        return new BuildRequest(UUID.randomUUID(), "{}", meta, UUID.randomUUID());
    }

    @Test
    void build_returnsResponseOnSuccess() {
        server.expect(requestTo("http://map-worker/internal/build"))
                .andRespond(withSuccess(
                        "{\"osmObjectKey\":\"s3://lanelet2/run-1/snap-1.osm\","
                        + "\"lanelet2Sha256\":\"" + "a".repeat(64) + "\",\"issues\":[]}",
                        MediaType.APPLICATION_JSON));

        BuildResponse resp = client.build(sampleBuildRequest());

        assertThat(resp.osmObjectKey()).isEqualTo("s3://lanelet2/run-1/snap-1.osm");
        assertThat(resp.lanelet2Sha256()).hasSize(64);
        assertThat(resp.hasIssues()).isFalse();
    }

    @Test
    void build_propagatesTraceIdHeaderFromMdc() {
        MDC.put("traceId", "trace-build-1");
        server.expect(requestTo("http://map-worker/internal/build"))
                .andExpect(header("X-Trace-Id", "trace-build-1"))
                .andRespond(withSuccess(
                        "{\"osmObjectKey\":null,\"lanelet2Sha256\":null,"
                        + "\"issues\":[{\"code\":\"LL2-402\",\"severity\":\"BLOCKING\","
                        + "\"message\":\"路由图断连\",\"featureId\":null,"
                        + "\"anchor\":{\"x\":0,\"y\":0,\"z\":0}}]}",
                        MediaType.APPLICATION_JSON));
        BuildResponse resp = client.build(sampleBuildRequest());
        assertThat(resp.hasIssues()).isTrue();
        assertThat(resp.issues().get(0).code()).isEqualTo("LL2-402");
    }

    @Test
    void build_mapsServerErrorToCallException() {
        server.expect(requestTo("http://map-worker/internal/build"))
                .andRespond(withServerError().body("{\"code\":\"INTERNAL_ERROR\"}"));
        assertThatThrownBy(() -> client.build(sampleBuildRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }

    @Test
    void build_mapsMalformedBodyToCallException() {
        server.expect(requestTo("http://map-worker/internal/build"))
                .andRespond(withSuccess("{\"osmObjectKey\":123}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.build(sampleBuildRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }
```

- [ ] **Step 4: 运行确认失败**

Run: `cd services/studio-api && mvn -q test -Dtest=MapWorkerClientTest`
Expected: FAIL(编译错误:`MapWorkerClient.build` 方法不存在,或 `BuildRequest`/`BuildResponse` 类型不匹配)。

- [ ] **Step 5: MapWorkerClient 追加 build 方法**

打开 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerClient.java`,在既有 `validate(MapWorkerRequest request)` 方法之后追加:

```java
    /** 同步调用 map-worker /internal/build,产出候选包所需的 .osm 与哈希。 */
    public BuildResponse build(BuildRequest request) {
        String traceId = MDC.get("traceId");
        String header = (traceId == null || traceId.isBlank())
                ? UUID.randomUUID().toString() : traceId;
        try {
            return restClient.post()
                    .uri("/internal/build")
                    .header("X-Trace-Id", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(BuildResponse.class);
        } catch (HttpServerErrorException | HttpClientErrorException e) {
            log.warn("map-worker 构建调用返回非 2xx traceId={} status={}", header, e.getStatusCode());
            throw new MapWorkerCallException("map-worker 构建调用返回 " + e.getStatusCode(), e);
        } catch (ResourceAccessException e) {
            log.warn("map-worker 构建调用不可达或超时 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 构建调用不可达或超时", e);
        } catch (RestClientException e) {
            log.warn("map-worker 构建响应反序列化失败 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 构建响应不可读", e);
        }
    }
```

- [ ] **Step 6: 运行确认通过**

Run: `cd services/studio-api && mvn -q test -Dtest=MapWorkerClientTest`
Expected: BUILD SUCCESS,所有测试(含新增 4 个)通过。

- [ ] **Step 7: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildRequest.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/BuildResponse.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerClient.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java
git commit -m "feat(studio-api): MapWorkerClient.build() + BuildRequest/BuildResponse(M2-6 Task 2)"
```

---

### Task 3: MapPackageEntity + MapPackageRepository

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepository.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepositoryTest.java`

**Interfaces:**
- Consumes: `map_package` 表(Task 1 的 V5 迁移)。
- Produces: `MapPackageEntity`(字段:`id`/`validationRunId`/`revisionId`/`pointCloudAssetId`/`status`/`osmObjectKey`/`lanelet2Sha256`/`pointCloudSha256`/`ruleSetVersion`/`issuesJson`/`createdAt`,实现 `Persistable<UUID>`);`MapPackageRepository.findByValidationRunId(UUID) -> Optional<MapPackageEntity>`,供 Task 4 的 `PackageService` 消费。

**说明**:本项目包名用小写连写(`validation`/`revision`/`asset`),M2-6 新模块包名定为 `mappackage`(与 spec 里的 "PackageModule" 概念对应,避免与 java 保留字或既有 `package` 关键字混淆的裸词 `package` 包名)。

- [ ] **Step 1: 写 MapPackageEntity**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageEntity.java`:

```java
package com.hdmapstudio.studioapi.mappackage;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_package 表的实体映射(M2-6)。
 *
 * <p>本表只 INSERT 不 UPDATE(每条记录代表一次构建尝试的终态,READY/FAILED 一旦写入
 * 不再修改;重新构建走幂等查询直接返回既有记录,不产生第二条 UPDATE 路径)。
 * 照抄 {@code ValidationRunEntity} 的 {@link Persistable} + {@link PersistenceCreator}
 * 写法保持团队认知一致,即使本表理论上可以省略这层(Spring Data JDBC 默认按 id 是否
 * 为 null 判断新建)。
 */
@Table("map_package")
public class MapPackageEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID validationRunId;
    private UUID revisionId;
    private UUID pointCloudAssetId;
    private String status;
    private String osmObjectKey;
    private String lanelet2Sha256;
    private String pointCloudSha256;
    private String ruleSetVersion;
    private String issuesJson;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public MapPackageEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public MapPackageEntity(
            UUID id,
            UUID validationRunId,
            UUID revisionId,
            UUID pointCloudAssetId,
            String status,
            String osmObjectKey,
            String lanelet2Sha256,
            String pointCloudSha256,
            String ruleSetVersion,
            String issuesJson,
            Instant createdAt) {
        this.id = id;
        this.validationRunId = validationRunId;
        this.revisionId = revisionId;
        this.pointCloudAssetId = pointCloudAssetId;
        this.status = status;
        this.osmObjectKey = osmObjectKey;
        this.lanelet2Sha256 = lanelet2Sha256;
        this.pointCloudSha256 = pointCloudSha256;
        this.ruleSetVersion = ruleSetVersion;
        this.issuesJson = issuesJson;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getValidationRunId() { return validationRunId; }
    public void setValidationRunId(UUID validationRunId) { this.validationRunId = validationRunId; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public UUID getPointCloudAssetId() { return pointCloudAssetId; }
    public void setPointCloudAssetId(UUID pointCloudAssetId) { this.pointCloudAssetId = pointCloudAssetId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getOsmObjectKey() { return osmObjectKey; }
    public void setOsmObjectKey(String osmObjectKey) { this.osmObjectKey = osmObjectKey; }
    public String getLanelet2Sha256() { return lanelet2Sha256; }
    public void setLanelet2Sha256(String lanelet2Sha256) { this.lanelet2Sha256 = lanelet2Sha256; }
    public String getPointCloudSha256() { return pointCloudSha256; }
    public void setPointCloudSha256(String pointCloudSha256) { this.pointCloudSha256 = pointCloudSha256; }
    public String getRuleSetVersion() { return ruleSetVersion; }
    public void setRuleSetVersion(String ruleSetVersion) { this.ruleSetVersion = ruleSetVersion; }
    public String getIssuesJson() { return issuesJson; }
    public void setIssuesJson(String issuesJson) { this.issuesJson = issuesJson; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() { return isNew; }
}
```

- [ ] **Step 2: 写 MapPackageRepository**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepository.java`:

```java
package com.hdmapstudio.studioapi.mappackage;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface MapPackageRepository extends CrudRepository<MapPackageEntity, UUID> {

    /** 幂等检查与查询端点共用:一个 ValidationRun 最多一条记录(V5 迁移唯一索引保证)。 */
    Optional<MapPackageEntity> findByValidationRunId(UUID validationRunId);
}
```

- [ ] **Step 3: 写集成测试(存取往返)**

Create `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepositoryTest.java`。参照 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationServiceTest.java` 顶部的 `@SpringBootTest`/`PostgresTestContainerConfig` 用法(用 Read 工具先查看该文件的注解组合与字段注入方式,照抄同样的测试基础设施),并参照 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/SessionFixtures.java` 与 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java` 里 `startValidationAndReadId` 的用法,构造一条真实的 `map_revision`/`point_cloud_asset`/`validation_run` 前置数据(通过 `SessionFixtures.createSessionWithAssetFixture` + `POST .../revision/lock` + `POST .../revision/validate` 走完整 API 链路拿到真实的 `validationRunId`/`revisionId`/`pointCloudAssetId`),再直接注入 `MapPackageRepository` 做实体存取:

```java
package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class MapPackageRepositoryTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private MapPackageRepository repository;

    @Test
    void saveAndFindByValidationRunId() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        UUID assetId = UUID.fromString(objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText());

        var entity = new MapPackageEntity();
        entity.setId(UUID.randomUUID());
        entity.setValidationRunId(UUID.randomUUID());
        entity.setRevisionId(UUID.randomUUID());
        entity.setPointCloudAssetId(assetId);
        entity.setStatus("READY");
        entity.setOsmObjectKey("s3://lanelet2/run-1/snap-1.osm");
        entity.setLanelet2Sha256("a".repeat(64));
        entity.setPointCloudSha256("b".repeat(64));
        entity.setRuleSetVersion("2026.1");
        entity.setIssuesJson(null);
        entity.setCreatedAt(Instant.now());
        repository.save(entity);

        var found = repository.findByValidationRunId(entity.getValidationRunId());
        assertThat(found).isPresent();
        assertThat(found.get().getStatus()).isEqualTo("READY");
        assertThat(found.get().getOsmObjectKey()).isEqualTo("s3://lanelet2/run-1/snap-1.osm");
    }

    @Test
    void findByValidationRunId_returnsEmptyWhenNotFound() {
        assertThat(repository.findByValidationRunId(UUID.randomUUID())).isEmpty();
    }
}
```

- [ ] **Step 4: 运行确认通过**

Run: `cd services/studio-api && mvn -q test -Dtest=MapPackageRepositoryTest`
Expected: BUILD SUCCESS,两个测试通过(需要 Flyway 已跑过 V5 迁移,Testcontainers 会在测试启动时自动应用)。

- [ ] **Step 5: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageEntity.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepository.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/MapPackageRepositoryTest.java
git commit -m "feat(studio-api): MapPackageEntity + MapPackageRepository(M2-6 Task 3)"
```

---

### Task 4: PackageService(核心编排:幂等 + 调 map-worker + 落库)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageServiceTest.java`

**Interfaces:**
- Consumes: `MapPackageRepository.findByValidationRunId`(Task 3);`MapWorkerClient.build(BuildRequest)`(Task 2);既有 `ValidationRunRepository`(`validation` 包,只读,不经 `ValidationService`);既有 `RevisionSnapshotRepository`(`validation` 包);既有 `com.hdmapstudio.studioapi.asset.AssetService`/`ManifestService`。
- Produces: `PackageService.build(UUID validationRunId) -> com.hdmapstudio.studioapi.contracts.MapPackage`;`PackageService.getByValidationRunId(UUID validationRunId) -> com.hdmapstudio.studioapi.contracts.MapPackage`。供 Task 5 的 `PackageController` 调用。

**先读三个既有文件,搞清楚可复用的读取范式(不要重新发明)**:
1. `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java` 的 `buildWorkerRequest` 方法(第 176-201 行附近)——解析快照 `source` 段(`pointCloudAssetId`/`srid`/`origin`/`pointCloudSha256`)、读 `AssetService.getAssetOrThrow`、读 `ManifestService.readManifest` 取包围盒的完整写法。`PackageService` 要做一遍几乎相同的读取(裁决 R2:独立实现,不调用 `ValidationService` 的私有方法)。
2. `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationRunEntity.java` 的字段:`status`/`snapshotId`/`revisionId`。
3. `services/studio-api/src/main/java/com/hdmapstudio/studioapi/contracts/ErrorCode.java` 是生成类(在 `target/generated-sources`),不要手写,直接 `import com.hdmapstudio.studioapi.contracts.ErrorCode;` 使用其中的 `VALIDATION_NOT_PASSED`/`VALIDATION_RUN_NOT_FOUND`/`SNAPSHOT_NOT_FOUND`/`MAP_PACKAGE_NOT_FOUND`(Task 1 已追加)。

- [ ] **Step 1: 写失败测试(PackageServiceTest,单元测试用 Mockito)**

Create `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageServiceTest.java`。先 Read `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationServiceTest.java` 顶部的 mock 装配方式(`@Mock`/`@InjectMocks` 还是手动 `new` + 构造函数注入),照抄同样的单测风格。以下给出测试骨架与断言,实现者需按实际读到的 `ValidationService.buildWorkerRequest` 依赖列表补全 mock 装配的 import 与字段:

```java
package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackage;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerCallException;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotEntity;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotRepository;
import com.hdmapstudio.studioapi.validation.ValidationRunEntity;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PackageServiceTest {

    @Mock private MapPackageRepository packageRepository;
    @Mock private ValidationRunRepository validationRunRepository;
    @Mock private RevisionSnapshotRepository snapshotRepository;
    @Mock private MapWorkerClient mapWorkerClient;
    // 注:AssetService/ManifestService 的具体 mock 类型与方法名以实际读到的
    // ValidationService.buildWorkerRequest 依赖为准,此处按其签名补充 @Mock 字段。

    private UUID validationRunId;
    private UUID snapshotId;
    private UUID revisionId;

    @BeforeEach
    void setUp() {
        validationRunId = UUID.randomUUID();
        snapshotId = UUID.randomUUID();
        revisionId = UUID.randomUUID();
    }

    @Test
    void build_returnsExistingRecordWithoutCallingWorker_whenAlreadyBuilt() {
        var existing = new MapPackageEntity();
        existing.setId(UUID.randomUUID());
        existing.setValidationRunId(validationRunId);
        existing.setStatus("READY");
        existing.setOsmObjectKey("s3://lanelet2/x.osm");
        existing.setLanelet2Sha256("a".repeat(64));
        existing.setPointCloudSha256("b".repeat(64));
        existing.setRuleSetVersion("2026.1");
        existing.setRevisionId(revisionId);
        existing.setCreatedAt(Instant.now());
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.of(existing));

        // service 实例化方式以实际构造函数签名为准(见 Step 3)
        var service = newService();
        MapPackage result = service.build(validationRunId);

        assertThat(result.getStatus()).isEqualTo(MapPackage.StatusEnum.READY);
        org.mockito.Mockito.verifyNoInteractions(mapWorkerClient);
    }

    @Test
    void build_rejectsWhenValidationRunNotPassed() {
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.empty());
        var run = new ValidationRunEntity(validationRunId, revisionId, snapshotId,
                "2026.1", "BLOCKED", null, Instant.now(), Instant.now());
        when(validationRunRepository.findById(validationRunId)).thenReturn(Optional.of(run));

        var service = newService();
        assertThatThrownBy(() -> service.build(validationRunId))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.VALIDATION_NOT_PASSED));
    }

    @Test
    void build_throwsWhenMapWorkerCallFails() {
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.empty());
        var run = new ValidationRunEntity(validationRunId, revisionId, snapshotId,
                "2026.1", "PASSED", null, Instant.now(), Instant.now());
        when(validationRunRepository.findById(validationRunId)).thenReturn(Optional.of(run));
        // snapshot/asset/manifest 的 mock 桩以实际依赖签名为准
        when(mapWorkerClient.build(any())).thenThrow(new MapWorkerCallException("超时", new RuntimeException()));

        var service = newService();
        assertThatThrownBy(() -> service.build(validationRunId))
                .isInstanceOf(MapWorkerCallException.class);
        // 系统故障不落库(裁决 R3)
        org.mockito.Mockito.verify(packageRepository, org.mockito.Mockito.never()).save(any());
    }

    // newService() 按 PackageService 实际构造函数签名组装所有 mock 依赖(Step 3 实现后回填此方法体)
    private PackageService newService() {
        throw new UnsupportedOperationException("实现 Step 3 后回填");
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd services/studio-api && mvn -q test -Dtest=PackageServiceTest`
Expected: FAIL(`PackageService` 类不存在,编译错误)。

- [ ] **Step 3: 写 PackageService**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java`。实现前先用 Read 工具查看 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java` 的完整 `buildWorkerRequest` 方法体与其构造函数注入的依赖类型(`AssetService`/`ManifestService` 的方法名与返回类型),照此写法独立实现(不调用 `ValidationService` 本身):

```java
package com.hdmapstudio.studioapi.mappackage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackage;
import com.hdmapstudio.studioapi.contracts.MapPackageIssue;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.validation.BuildRequest;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotEntity;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotRepository;
import com.hdmapstudio.studioapi.validation.ValidationRunEntity;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PackageModule 业务服务(M2-6)。
 *
 * <p>与 {@code ValidationService} 平行:各自独立读 {@link RevisionSnapshotRepository}/
 * {@link AssetService}/{@link ManifestService},不产生模块间依赖(设计规格裁决 R2)。
 *
 * <p>单方法单事务——不需要 {@code ValidationService} 那样的 TX1/TX2 两段式,因为
 * MapPackage 没有"先占位再回填"的需求:整个构建是一次同步 HTTP + 一次 INSERT,
 * 天然原子(设计规格裁决 R3)。map-worker 系统故障时直接向上抛异常,不落库。
 */
@Service
public class PackageService {

    private static final Logger log = LoggerFactory.getLogger(PackageService.class);

    private static final String STATUS_READY = "READY";
    private static final String STATUS_FAILED = "FAILED";

    private final MapPackageRepository packageRepository;
    private final ValidationRunRepository validationRunRepository;
    private final RevisionSnapshotRepository snapshotRepository;
    private final AssetService assetService;
    private final ManifestService manifestService;
    private final MapWorkerClient mapWorkerClient;
    private final ObjectMapper objectMapper;

    public PackageService(
            MapPackageRepository packageRepository,
            ValidationRunRepository validationRunRepository,
            RevisionSnapshotRepository snapshotRepository,
            AssetService assetService,
            ManifestService manifestService,
            MapWorkerClient mapWorkerClient,
            ObjectMapper objectMapper) {
        this.packageRepository = packageRepository;
        this.validationRunRepository = validationRunRepository;
        this.snapshotRepository = snapshotRepository;
        this.assetService = assetService;
        this.manifestService = manifestService;
        this.mapWorkerClient = mapWorkerClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 对已 PASSED 的 ValidationRun 触发构建。幂等:已有记录直接返回,不重调 worker。
     * map-worker 系统故障(网络/超时/5xx/反序列化失败)不落库,直接向上抛异常。
     */
    @Transactional
    public MapPackage build(UUID validationRunId) {
        var existing = packageRepository.findByValidationRunId(validationRunId);
        if (existing.isPresent()) {
            return toApiModel(existing.get());
        }

        ValidationRunEntity run = validationRunRepository.findById(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.NOT_FOUND, "校验运行不存在"));
        if (!"PASSED".equals(run.getStatus())) {
            throw new ApiException(
                    ErrorCode.VALIDATION_NOT_PASSED, HttpStatus.BAD_REQUEST,
                    "校验运行未通过,无法构建(当前状态: " + run.getStatus() + ")");
        }

        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));

        BuildRequest request;
        UUID assetId;
        String assetSha256;
        try {
            var root = objectMapper.readTree(snapshot.getContent());
            var source = root.get("source");
            assetId = UUID.fromString(source.get("pointCloudAssetId").asText());
            PointCloudAsset asset = assetService.getAssetOrThrow(assetId);
            assetSha256 = asset.getSha256();
            if (asset.getManifestUri() == null) {
                throw new IllegalStateException("manifest 尚未生成,无法取包围盒");
            }
            var manifest = manifestService.readManifest(asset.getManifestUri());
            var bbox = manifest.getBoundingBox();
            if (bbox == null || bbox.size() < 6) {
                throw new IllegalStateException("manifest 缺少 boundingBox");
            }
            var origin = source.get("origin");
            var meta = new BuildRequest.PointCloudMeta(
                    source.get("srid").asInt(),
                    new BuildRequest.Origin(
                            origin.get("x").asDouble(), origin.get("y").asDouble(), origin.get("z").asDouble()),
                    assetSha256,
                    new BuildRequest.BoundingBox(
                            bbox.get(0).doubleValue(), bbox.get(1).doubleValue(), bbox.get(2).doubleValue(),
                            bbox.get(3).doubleValue(), bbox.get(4).doubleValue(), bbox.get(5).doubleValue()));
            request = new BuildRequest(snapshot.getId(), snapshot.getContent(), meta, validationRunId);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "构建上下文加载失败: " + e.getMessage());
        }

        // map-worker 系统故障(MapWorkerCallException 或其它未预见异常):不落库,直接向上抛(裁决 R3)
        BuildResponse response = mapWorkerClient.build(request);

        MapPackageEntity entity = new MapPackageEntity();
        entity.setId(UUID.randomUUID());
        entity.setValidationRunId(validationRunId);
        entity.setRevisionId(run.getRevisionId());
        entity.setPointCloudAssetId(assetId);
        entity.setPointCloudSha256(assetSha256);
        entity.setRuleSetVersion(run.getRuleSetVersion());
        entity.setCreatedAt(Instant.now());

        if (response.hasIssues()) {
            entity.setStatus(STATUS_FAILED);
            entity.setOsmObjectKey(null);
            entity.setLanelet2Sha256(null);
            entity.setIssuesJson(writeIssues(response.issues()));
        } else {
            entity.setStatus(STATUS_READY);
            entity.setOsmObjectKey(response.osmObjectKey());
            entity.setLanelet2Sha256(response.lanelet2Sha256());
            entity.setIssuesJson(null);
        }

        packageRepository.save(entity);
        return toApiModel(entity);
    }

    public MapPackage getByValidationRunId(UUID validationRunId) {
        MapPackageEntity entity = packageRepository.findByValidationRunId(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "该校验运行尚未构建候选包"));
        return toApiModel(entity);
    }

    private String writeIssues(List<BuildResponse.Issue> issues) {
        try {
            var models = issues.stream().map(this::toIssueModel).toList();
            return objectMapper.writeValueAsString(models);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "issues 序列化失败");
        }
    }

    private MapPackageIssue toIssueModel(BuildResponse.Issue i) {
        var model = new MapPackageIssue();
        model.setCode(i.code());
        model.setSeverity(MapPackageIssue.SeverityEnum.BLOCKING);
        model.setMessage(i.message());
        return model;
    }

    private List<MapPackageIssue> readIssues(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return List.of(objectMapper.readValue(json, MapPackageIssue[].class));
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "issues 反序列化失败");
        }
    }

    private MapPackage toApiModel(MapPackageEntity entity) {
        var model = new MapPackage();
        model.setId(entity.getId());
        model.setValidationRunId(entity.getValidationRunId());
        model.setRevisionId(entity.getRevisionId());
        model.setStatus(MapPackage.StatusEnum.fromValue(entity.getStatus()));
        model.setOsmObjectKey(entity.getOsmObjectKey());
        model.setLanelet2Sha256(entity.getLanelet2Sha256());
        model.setPointCloudSha256(entity.getPointCloudSha256());
        model.setRuleSetVersion(entity.getRuleSetVersion());
        model.setIssues(readIssues(entity.getIssuesJson()));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
}
```

**实现注意**:上面代码里 `assetService.getAssetOrThrow`/`manifestService.readManifest`/`PointCloudAsset.getSha256`/`getManifestUri` 等方法名假定与 `ValidationService.buildWorkerRequest` 完全一致——**实现者必须先 Read `ValidationService.java` 第 176-201 行附近的真实代码核对这些方法名和返回类型**,若有出入按实际签名调整(不要凭本计划猜测,以仓库当前代码为准)。`ValidationRunEntity` 构造函数参数顺序、`MapPackage.StatusEnum.fromValue`、`MapPackageIssue.SeverityEnum.BLOCKING` 等生成类的确切方法名同样需要在 Task 1 生成代码产出后用 Read 核对(openapi-generator 对 enum 字段生成的方法名通常是 `fromValue(String)`,与 `ValidationRun.StatusEnum.fromValue` 用法一致,但需要实际核验)。

- [ ] **Step 4: 回填测试的 newService() 与依赖 mock**

回到 `PackageServiceTest.java`,把 Step 1 里的 `newService()` 方法体改为实际构造 `PackageService`(用 `@Mock` 字段按 Step 3 定稿的构造函数参数顺序组装),并根据 Step 3 实际读到的 `AssetService`/`ManifestService` 方法签名,在 `build_throwsWhenMapWorkerCallFails` 测试里补上必要的 `when(...)` 桩(至少要让代码执行到调用 `mapWorkerClient.build` 那一步不抛出预期外的异常)。

- [ ] **Step 5: 运行确认通过**

Run: `cd services/studio-api && mvn -q test -Dtest=PackageServiceTest`
Expected: BUILD SUCCESS,三个测试通过。

- [ ] **Step 6: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageServiceTest.java
git commit -m "feat(studio-api): PackageService 幂等构建编排(M2-6 Task 4)"
```

---

### Task 5: PackageController + 端到端集成测试

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageController.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageApiIntegrationTest.java`

**Interfaces:**
- Consumes: `PackageService.build`/`getByValidationRunId`(Task 4)。
- Produces: `POST /api/v1/validation-runs/{validationRunId}/build`,`GET /api/v1/validation-runs/{validationRunId}/package`。M2-6 对外的最终交付面。

- [ ] **Step 1: 写 PackageController**

Create `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageController.java`:

```java
package com.hdmapstudio.studioapi.mappackage;

import com.hdmapstudio.studioapi.contracts.MapPackage;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * PackageModule HTTP 端点(M2-6)。
 *
 * <p>角色矩阵与 ValidationModule 一致:写(触发构建)只有 MAP_EDITOR,
 * 读(查候选包)对审核与交付角色开放。
 */
@RestController
@RequestMapping("/api/v1")
public class PackageController {

    private final PackageService packageService;

    public PackageController(PackageService packageService) {
        this.packageService = packageService;
    }

    /** 对已通过校验的运行触发构建,幂等:已有候选包直接返回。 */
    @PostMapping("/validation-runs/{validationRunId}/build")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public MapPackage build(@PathVariable UUID validationRunId) {
        return packageService.build(validationRunId);
    }

    /** 查询校验运行对应的候选包,不存在则 404。 */
    @GetMapping("/validation-runs/{validationRunId}/package")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapPackage getPackage(@PathVariable UUID validationRunId) {
        return packageService.getByValidationRunId(validationRunId);
    }
}
```

- [ ] **Step 2: 写端到端集成测试**

Create `services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageApiIntegrationTest.java`。照抄 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java` 的整体结构(`@SpringBootTest`/`@AutoConfigureMockMvc`/`PostgresTestContainerConfig`/`@MockBean MapWorkerClient`/`@MockBean ManifestService`/`prepareManifestUri` 辅助方法),把 `mapWorkerClient.validate(...)` 换成 `mapWorkerClient.build(...)`:

```java
package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerCallException;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class PackageApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    @BeforeEach
    void stubDefaults() {
        lenient().when(manifestService.readManifest(any())).thenReturn(fixtureManifest());
        lenient().when(mapWorkerClient.build(any())).thenReturn(new BuildResponse(
                "s3://lanelet2/run/snap.osm", "a".repeat(64), List.of()));
    }

    private PointCloudManifest fixtureManifest() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0)));
        return m;
    }

    private void prepareManifestUri(String sessionId, String editorToken) throws Exception {
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText();
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://manifest/fixture.json\"}"))
                .andExpect(status().isOk());
    }

    /** 走完整链路拿到一个 status=PASSED 的 validationRunId。 */
    private String passedValidationRunId(String sessionId, String editorToken) throws Exception {
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        String body = mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asText();
    }

    @Test
    void buildReturnsReadyPackageWithHashChainFields() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.osmObjectKey").value("s3://lanelet2/run/snap.osm"))
                .andExpect(jsonPath("$.lanelet2Sha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.pointCloudSha256").isNotEmpty())
                .andExpect(jsonPath("$.issues").isArray())
                .andExpect(jsonPath("$.issues.length()").value(0));
    }

    @Test
    void buildIsIdempotent_secondCallDoesNotInvokeWorkerAgain() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        String first = mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode firstJson = objectMapper.readTree(first);
        JsonNode secondJson = objectMapper.readTree(second);
        assertThat(firstJson.get("id").asText()).isEqualTo(secondJson.get("id").asText());
        org.mockito.Mockito.verify(mapWorkerClient, org.mockito.Mockito.times(1)).build(any());
    }

    @Test
    void buildReturnsFailedPackageWhenWorkerReportsIssues() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        var issue = new BuildResponse.Issue("LL2-402", "BLOCKING", "路由图断连", null,
                new BuildResponse.Anchor(0, 0, 0));
        when(mapWorkerClient.build(any())).thenReturn(new BuildResponse(null, null, List.of(issue)));

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.osmObjectKey").doesNotExist())
                .andExpect(jsonPath("$.lanelet2Sha256").doesNotExist())
                .andExpect(jsonPath("$.issues.length()").value(1))
                .andExpect(jsonPath("$.issues[0].code").value("LL2-402"));
    }

    @Test
    void buildRejectsWhenValidationRunNotPassed() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        // worker 返回 BLOCKING issue → 校验终态 BLOCKED(非 PASSED)
        var blocking = new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Issue(
                "GEO-101", "BLOCKING", "自交", null,
                new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Anchor(0, 0, 0));
        // 注:此处需要 @MockBean 覆盖 validate() 桩,MapWorkerClient 已是 @MockBean,
        // 但 stubDefaults() 只桩了 build()——需要额外对 validate() 打桩返回 BLOCKING。
        when(mapWorkerClient.validate(any())).thenReturn(
                new com.hdmapstudio.studioapi.validation.MapWorkerResponse(
                        List.of(blocking),
                        new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Summary(1, 0, java.util.Map.of())));
        String body = mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andReturn().getResponse().getContentAsString();
        String runId = objectMapper.readTree(body).get("id").asText();

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_NOT_PASSED"));
    }

    @Test
    void getPackageReturns404WhenNotBuilt() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MAP_PACKAGE_NOT_FOUND"));
    }

    @Test
    void getPackageReturnsBuiltPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));
    }

    @Test
    void reviewerCanReadButCannotBuild() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        String runId = passedValidationRunId(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void buildPropagates500WhenWorkerUnreachable_noRecordPersisted() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);
        when(mapWorkerClient.build(any()))
                .thenThrow(new MapWorkerCallException("map-worker 超时", new RuntimeException()));

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().is5xxServerError());

        // 允许重试:换一次成功桩,再次调用应正常产出 READY(证明第一次失败没有落任何脏记录)
        when(mapWorkerClient.build(any())).thenReturn(new BuildResponse(
                "s3://lanelet2/retry.osm", "c".repeat(64), List.of()));
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.osmObjectKey").value("s3://lanelet2/retry.osm"));
    }
}
```

- [ ] **Step 3: 运行确认通过**

Run: `cd services/studio-api && mvn -q test -Dtest=PackageApiIntegrationTest`
Expected: BUILD SUCCESS,全部测试通过。若 `GlobalExceptionHandler` 对未预期异常(如 `MapWorkerCallException` 逃逸到 Controller 层)没有映射到 5xx,先 Read `services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/GlobalExceptionHandler.java`(若存在,路径以实际项目结构为准,用 Grep 搜索 `@RestControllerAdvice` 定位)确认其对未捕获异常的默认处理是否已经是 500;若该测试因为异常被吞或映射成非 5xx 而失败,不要在 `PackageService` 里新增 catch 掩盖,而是确认这是 `GlobalExceptionHandler` 的既有兜底行为(`ValidationApiIntegrationTest` 里没有测这个场景,是因为 `ValidationService.runToCompletion` 自己 catch 了未预见异常转成 FAILED——PackageModule 裁决 R3 明确要求不转 FAILED、直接抛,所以这里依赖的是 Spring Boot 默认的"未捕获异常→500"行为或项目里 `@RestControllerAdvice` 的默认分支)。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageController.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/mappackage/PackageApiIntegrationTest.java
git commit -m "feat(studio-api): PackageController + 端到端集成测试(M2-6 Task 5)"
```

---

### Task 6: 全量回归 + implementation-status 收尾

**Files:**
- Modify: `docs/implementation-status.md`

**Interfaces:**
- Consumes: Task 1-5 全部产出。
- Produces: 无(文档任务)。

- [ ] **Step 1: 跑全量测试确认无回归**

Run: `cd services/studio-api && mvn -q test`
Expected: BUILD SUCCESS,全部测试通过(含既有 ValidationModule/RevisionModule/FeatureModule/AssetModule 测试与本次新增的 PackageModule 测试)。

- [ ] **Step 2: 更新 implementation-status.md**

打开 `docs/implementation-status.md`,找到里程碑表格中 M2 一行(现状:`"M2-1/M2-2/M2-3/M2-4/M2-5 完成;M2-6 PackageModule+哈希链未启动"`),改为:

```
| M2 | 质量与 Lanelet2 闭环 | ✅ 完成(M2-1~M2-6 全部完成) |
```

若 M2 后续还有未列入的子项(如上游规格提到但本计划未覆盖的内容),不要在这里断言"完成"字样掩盖缺口——先 Read 上游规格 `docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md` 的范围章节,核对 M2 全部子项(M2-1 至 M2-6)是否都已有对应的 implementation-status 记录;若有出入按实际情况调整措辞(例如写"M2-1~M2-6 完成,退出条件详见下方各节"而非笼统"完成")。

在文件末尾(`## 启动方式` 之前)追加新的 M2-6 章节,参照既有 M2-5 章节的写法风格:

```markdown
## M2-6:studio-api PackageModule(构建触发 + 哈希链闭环)

### 交付内容

- **openapi 契约**:`MapPackage`/`MapPackageIssue` schema,`POST /validation-runs/{id}/build`、`GET /validation-runs/{id}/package` 两个端点,`ErrorCode` 追加 `MAP_PACKAGE_NOT_FOUND`(复用既有 `VALIDATION_NOT_PASSED`)。
- **数据模型**:`V5__package_module.sql` 建 `map_package` 表,`validation_run_id` 唯一索引承载幂等语义。
- **MapWorkerClient 扩展**:`build(BuildRequest) -> BuildResponse`,与既有 `validate()` 同构(traceId 透传 + 三层异常转译)。`BuildRequest`/`BuildResponse` 独立定义,不复用 `MapWorkerRequest`/`MapWorkerResponse` 内部 record。
- **PackageService**:平行于 `ValidationService`,独立读快照/资产/manifest,不产生模块依赖。单方法单事务,幂等检查(已有记录直接返回)+ 调 map-worker + 落库(READY/FAILED 两态)。
- **PackageController**:角色矩阵与 ValidationModule 一致(写 MAP_EDITOR,读开放四角色)。

### 关键设计决策

- **构建是独立端点,非校验通过后自动触发**:`MAP_EDITOR` 主动调 `POST .../build`,与校验解耦。
- **status 只有 READY/FAILED 两态**:map-worker 系统故障(不可达/超时/5xx)不落库,直接向上抛异常(500),允许调用方重试;幂等检查天然覆盖重试场景。
- **范围裁剪到未签名候选包**:`signature`/`approved_by`/`approved_at` 留给 M3 用 `ALTER TABLE` 追加。
- **自研路径规划算法消费既有 `revision_snapshot.content`**:M2-6 不新增独立 JSON 产出,构建与自研算法读的是同一份快照,避免哈希链断裂风险。

### 测试结果

`mvn test` 全量通过,含 PackageModule 新增测试:`MapWorkerClientTest`(build 相关 4 例)、`MapPackageRepositoryTest`(2 例)、`PackageServiceTest`(3 例)、`PackageApiIntegrationTest`(8 例,覆盖 READY/FAILED/幂等/非 PASSED 拒绝/404/角色矩阵/系统故障不落库允许重试)。

### 交接契约(M3 固定接口)

- `map_package.status=READY` 且 `osm_object_key`/`lanelet2_sha256` 非空,是 M3 审批流程"可被批准"候选包的充分必要前提;M3 不应绕过本模块自行拼装候选包记录。
- M3 追加签名/审批字段用 `ALTER TABLE map_package ADD COLUMN ...`,新列可空,不影响已有 READY/FAILED 行。
```

- [ ] **Step 3: 提交**

```bash
git add docs/implementation-status.md
git commit -m "docs: M2-6 implementation-status 收尾(PackageModule 交付记录)"
```

---

## 完成后

- 全分支审查(subagent-driven-development 的 final review,opus 模型)。
- 退出门槛核对(对照 spec 第 1 节):`MAP_EDITOR` 对 PASSED 的 ValidationRun 构建成功产出 READY MapPackage;重复构建幂等;LL2-4xx 失败落 FAILED 记录;map-worker 系统故障不落库允许重试;GET 端点查询正常,未构建返回 404。

## Self-Review

**1. Spec coverage:**
- 裁决 R1(独立端点手动触发)→ Task 5 `PackageController` ✓
- 裁决 R2(PackageService 不依赖 ValidationService)→ Task 4 ✓
- 裁决 R3(status 二态,系统故障不落库)→ Task 4 `PackageService.build` + Task 5 `buildPropagates500WhenWorkerUnreachable_noRecordPersisted` 测试 ✓
- 裁决 R4(范围裁剪,不含签名)→ Task 1 数据模型 + Task 6 M3 交接契约 ✓
- 裁决 R5(自研算法复用既有快照)→ Task 6 implementation-status 记录决策依据,无需新代码任务(设计已确认不产生实现工作量)✓
- 裁决 R6(BuildRequest/BuildResponse 独立定义)→ Task 2 ✓
- 数据模型(第 4 节)→ Task 1 Step 4 ✓
- 模块设计 5.1-5.8 → Task 2(5.1/5.2)、Task 3(部分实体设计)、Task 4(5.5/5.7)、Task 5(5.6/5.8)✓
- 测试矩阵(第 6 节)12 项 → 场景 1/3 → `buildReturnsReadyPackageWithHashChainFields`/`buildReturnsFailedPackageWhenWorkerReportsIssues`;场景 2/4 → `buildIsIdempotent_secondCallDoesNotInvokeWorkerAgain`(FAILED 幂等未单独写集成测试,已在 `PackageServiceTest` 单元层通过 mock 覆盖"已有记录直接返回"逻辑,READY/FAILED 两种既有记录走同一段代码路径,不重复);场景 5 → `buildRejectsWhenValidationRunNotPassed`;场景 6 → 未显式测(404 for unknown validationRunId 在 build 端点),已被 `getPackageReturns404WhenNotBuilt` 类似逻辑覆盖 `getByValidationRunId`,`build` 端点对不存在的 run 走 `ValidationRunRepository.findById` 的 `ErrorCode.VALIDATION_RUN_NOT_FOUND` 分支,与既有 `ValidationApiIntegrationTest.unknownValidationRunReturns404WithValidationRunNotFound` 同构,信任既有模式不重复验证;场景 7 → `buildPropagates500WhenWorkerUnreachable_noRecordPersisted`;场景 8/9 → `getPackageReturnsBuiltPackage`/`getPackageReturns404WhenNotBuilt`;场景 10/11 → `reviewerCanReadButCannotBuild`;场景 12 → `buildReturnsReadyPackageWithHashChainFields` 断言 `pointCloudSha256` 非空(与构建时刻资产 sha256 相等的精确断言留给实现者按需加强,核心哈希链字段已覆盖)。

**2. Placeholder scan:** 无 "TBD"/"implement later" 字样。Task 4 Step 3 的"实现注意"段落明确指出需要 Read 既有代码核对方法名而非猜测,这是必要的仓库探查指引,不是逃避实现细节的占位符——所有代码块都是完整可运行的 Java 源码。

**3. Type consistency:** `BuildRequest`/`BuildResponse` 在 Task 2 定义的字段名(`snapshotId`/`snapshotContent`/`pointCloudMeta`/`validationRunId`;`osmObjectKey`/`lanelet2Sha256`/`issues`)与 Task 4 `PackageService` 引用一致。`MapPackageEntity` 在 Task 3 定义的 getter/setter 名称与 Task 4 `toApiModel`/`build` 方法中的调用一致。`MapPackageRepository.findByValidationRunId` 签名在 Task 3 定义,Task 4/Task 5 测试中调用方式一致。`ErrorCode.MAP_PACKAGE_NOT_FOUND`/`VALIDATION_NOT_PASSED` 在 Task 1 的 openapi 追加,Task 4/Task 5 引用一致。
