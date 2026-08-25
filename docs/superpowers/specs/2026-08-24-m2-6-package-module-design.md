# M2-6 设计规格:studio-api PackageModule(构建触发 + 哈希链闭环)

> 上游权威规格:`docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md`(下称"上游规格")。
> 前置依赖:M2-5(map-worker 侧拓扑缝合 + `.osm` 生成 + lanelet2 回读验证 + MinIO 上传 + `/internal/build` 端点),已完成并合并 master。
> 本规格只覆盖 M2-6(studio-api 侧 PackageModule),不覆盖 M3(APP 审批与机器人交付)。

## 1. 范围与退出门槛

**M2-6 范围**:studio-api 新建 PackageModule,把已通过校验的 `ValidationRun` 接到 map-worker 的 `/internal/build`,产出未签名候选包(`MapPackage`),完成哈希链闭环第 4 环(`pointCloudSha256 → snapshotHash → validationRunId → lanelet2Sha256`)。

**M2-6 不做**(留给 M3):
- 不做签名(`signature` 字段)。
- 不做审批(`approvedBy`/`approvedAt`,`ApprovalModule` 未设计)。
- 不做发布/回滚(`deployment_job` 表、Release Agent)。
- 不做 Autoware 实际加载检查(那是发布链路的 `AW-501`)。

**退出门槛**:
1. `MAP_EDITOR` 对已 `PASSED` 的 `ValidationRun` 调用构建端点,成功产出 `MapPackage`(`status=READY`),含 `osmObjectKey`/`lanelet2Sha256`/`pointCloudSha256` 三项哈希链要素。
2. 重复调用同一 `validationRunId` 的构建端点是幂等的(不重复调 map-worker,直接返回已有记录)。
3. LL2-4xx 构建失败(map-worker 返回非空 `issues`)时落 `status=FAILED` 记录,不产出 `osmObjectKey`/`lanelet2Sha256`,前端可读取失败原因。
4. map-worker 系统故障(不可达/超时/5xx)不污染 `map_package` 表,允许调用方直接重试。
5. `GET` 端点可查询候选包状态,查不到时返回 404。

## 2. 现状基线(探查结论)

### 2.1 studio-api 已有(可复用范式)

M2-6 与 ValidationModule(M2-1~M2-4,已完成)是同构问题:"同步调 map-worker + 持久化结果"。PackageModule 直接复刻其模式,不引入新范式。

| 文件 | 现状 | M2-6 复用点 |
|---|---|---|
| `validation/MapWorkerClient.java` | `validate(MapWorkerRequest)->MapWorkerResponse`,MDC 取 traceId 作 `X-Trace-Id` 请求头,三层异常转译(`HttpServerErrorException\|HttpClientErrorException`/`ResourceAccessException`/`RestClientException` → 统一 `MapWorkerCallException`) | 新增 `build(BuildRequest)->BuildResponse` 方法,同一个类、同一套异常转译,不新建客户端 |
| `validation/MapWorkerConfig.java` | `mapWorkerRestClient` bean,`map-worker.base-url`/`map-worker.timeout-ms` 配置 | 直接复用同一个 `RestClient` bean,不新增超时配置(构建与校验均为同步 HTTP,无实测数据支撑拆分) |
| `validation/ValidationService.java` | `startValidation`(`@Transactional`,TX1)+ `runToCompletion`(非事务 + `TransactionTemplate` TX2)两段式;`buildWorkerRequest` 读快照 + 读 `PointCloudAsset` + 读 manifest 包围盒 | **不直接复用**(见裁决 R2)。`PackageService` 平行实现,自己注入 `RevisionSnapshotRepository`/`AssetService`,不依赖 `ValidationService` |
| `validation/RevisionSnapshotEntity.java` + Repository | 快照只增不改,`content` 存规范化 JSON 全文 | `PackageService` 读同一份快照传给 map-worker `/internal/build`(与校验用的必须是同一份内容,哈希链不断) |
| `validation/ValidationRunEntity.java` + Repository | `status` 枚举 `RUNNING/PASSED/BLOCKED/FAILED` | `PackageService.build()` 前置校验 `status==PASSED`,非 PASSED 拒绝构建 |
| `V4__validation_module.sql` | `validation_run`/`validation_issue` 用 `TEXT` 列存 JSON(注释:"Spring Data JDBC 没有内置的 JSONB 类型转换"),应用层 Jackson 序列化 | `map_package.issues_json` 沿用同一约定,不用 Postgres `JSONB` 类型 |
| `ValidationController.java` | `@RequestMapping("/api/v1")`,角色矩阵:写仅 `MAP_EDITOR`,读开放 `MAP_EDITOR/MAP_REVIEWER/DEPLOYMENT_MANAGER/SYSTEM_WORKER` | `PackageController` 照抄同一角色矩阵 |

### 2.2 map-worker 已有(M2-5 交付,M2-6 的输入契约)

来自 `docs/implementation-status.md` M2-6 交接契约章节:

- `/internal/build` 端点:`POST`,请求体 `{snapshotId, snapshotContent(str), pointCloudMeta, validationRunId}`(camelCase JSON),响应体 `{osmObjectKey, lanelet2Sha256, issues}`。
- `issues` 非空 = LL2-4xx 失败,`osmObjectKey`/`lanelet2Sha256` 为 `null`,不产出 `.osm`。
- `osmObjectKey` 格式固定:`s3://lanelet2/{validationRunId}/{snapshotId}.osm`。
- `lanelet2Sha256`:64 位小写十六进制,UTF-8 字节口径(`hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()`),与 studio-api `SnapshotSerializer.sha256` 同口径。
- map-worker 侧的 `issues` 元素结构:`{code, severity, message, featureId, anchor}`(`ValidationIssueModel`),LL2-4xx 场景 `severity` 恒为 `"BLOCKING"`,`anchor` 是占位 `(0,0,0)`(构建级问题无三维定位意义,详见 ADR-0002)。

### 2.3 openapi contracts 现状

`packages/contracts/openapi/studio-api.yaml` 顶部注释("不包含 MapRevision / SemanticFeature / ValidationRun / MapPackage / ...")已预留 `MapPackage` 名位,但当前**无任何 schema/path 定义**——M2-6 是从零新建,非扩展既有定义。

### 2.4 蓝图基线(裁剪依据)

蓝图第 236 行 `map_package` 表列基线:`id`、`revision_id`、`lanelet_sha256`、`manifest_jsonb`、`signature`、`status`。蓝图第 8.3 节地图包清单基线额外含 `approvedBy`/`approvedAt`/`signature`。这些是 M3(APP 审批)的产出,M2-6 按裁决 R4 裁剪范围。

## 3. 核心裁决

### 裁决 R1:构建是独立端点,由 MAP_EDITOR 手动触发(非校验通过后自动构建)

**问题**:蓝图 8.2 节字面顺序是"校验 → 构建 → 生成 MapPackage",容易读成"校验通过即自动构建"。

**裁决**:新增独立端点 `POST /validation-runs/{validationRunId}/build`,由 `MAP_EDITOR` 在校验通过后主动点击触发,与 `POST /map-sessions/{sessionId}/revision/validate` 解耦。

**理由**:校验可以反复跑(改草稿重跑),构建是相对重的操作(调 lanelet2 Worker + 上传 MinIO),不必每次校验都自动触发。类比 `ValidationController` 的显式触发风格,用户主动决定"这个版本我要构建候选包了"。

**代价若错**:若未来产品需求要求自动构建,只需在 `ValidationService.runToCompletion` 里追加一次 `PackageService.build()` 调用,`PackageService` 的编排逻辑不需要改动——两者已是解耦的独立方法。

### 裁决 R2:PackageService 平行于 ValidationService,不产生依赖

**问题**:`PackageService.build()` 需要读快照(`RevisionSnapshotRepository`)、读资产哈希(`AssetService`)、读包围盒(`ManifestService`)——这三样 `ValidationService.buildWorkerRequest` 已经实现过一遍。

**裁决**:`PackageService` 自己注入 `RevisionSnapshotRepository`/`AssetService`/`ManifestService`,独立实现一遍读取逻辑,不依赖注入 `ValidationService` 或调用其私有方法。

**理由**:`PackageService` 与 `ValidationService` 是同级模块(都消费 `RevisionSnapshotRepository` 这个共享数据源),不应该产生 `Package → Validation` 的单向依赖——这种依赖会让未来任一方的内部重构都要考虑对方,且语义上"构建候选包"不是"校验"的下游步骤(构建读的是 `ValidationRun` 已冻结的 `snapshotId`,不需要理解校验内部怎么跑的)。

**代价若错**:两处读取逻辑重复(约 15 行:解析快照 `source` 段 + 查 manifest 包围盒)。若后续发现两者总是同步变化,可提炼一个共享的 `SnapshotContextLoader` 工具类(不是 Service 依赖)。当前重复量小,YAGNI,不预先抽象。

### 裁决 R3:MapPackage.status 只有 READY/FAILED 两态,系统故障不落库

**问题**:`ValidationRun` 有 `RUNNING` 中间态(因为 TX1 先占位再调 worker),`MapPackage` 是否也要一个系统故障态(如 `ERROR`)来记录"曾经尝试构建但 worker 不可达"?

**裁决**:
- `status` 枚举只有 `READY`(成功,含 `osmObjectKey`/`lanelet2Sha256`)、`FAILED`(map-worker 返回非空 `issues`,业务失败)两态。
- map-worker 系统故障(网络/超时/5xx/反序列化失败,即 `MapWorkerCallException` 或未预见异常)**不写入 `map_package` 表**,直接向上抛异常,由 Controller 的全局异常处理器映射为 500。
- 幂等检查(`SELECT ... WHERE validation_run_id = ?`)因此天然覆盖重试:系统故障时表里没有行,下次调用会重新走一遍构建流程,不需要额外的"重置/清理 ERROR 记录"机制。

**理由**:系统故障不是业务结论,不应该污染候选包表。`ValidationRun` 需要 `RUNNING` 态是因为它在 TX1 就已经创建了行(为了让状态立刻对其他请求可见);`MapPackage` 没有"先占位"这个需求(整个构建是一次同步 HTTP + 一次 INSERT,天然原子),不需要中间态。

**代价若错**:若后续需要审计"这个 ValidationRun 曾经尝试构建但失败过几次",信息不会被持久化(只在日志里)。可通过应用日志的 `traceId` 关联弥补,不阻塞 M2-6 退出门槛。

### 裁决 R4:MapPackage 范围裁剪到"未签名候选包",签名/审批留给 M3

**问题**:蓝图 `map_package` 表列基线含 `signature`,清单基线(8.3 节)含 `approvedBy`/`approvedAt`/`signature`。这些是 M3(`ApprovalModule`)的产出,M3 的审批流程尚未设计。

**裁决**:`map_package` 表本次只建 M2-6 需要的列(`id`/`validation_run_id`/`revision_id`/`point_cloud_asset_id`/`status`/`osm_object_key`/`lanelet2_sha256`/`point_cloud_sha256`/`rule_set_version`/`issues_json`/`created_at`)。`signature`/`approved_by`/`approved_at` 等字段留给 M3 用 `ALTER TABLE` 追加,不在 M2-6 预建空列。

**理由**:M2-6 阶段就设计签名算法/审批人字段的类型和约束,但 `ApprovalModule` 还没设计,容易预判错误(比如签名算法选型、审批角色粒度)。里程碑表已明确 M2 退出条件不含签名,顺延到 M3 更符合"严格递增,不可跳跃"的项目约束。

**代价若错**:M3 需要一次 `ALTER TABLE ADD COLUMN`,这是低成本的向后兼容操作(新列可空,不影响已有行)。

### 裁决 R5:自研路径规划算法消费既有 revision_snapshot.content,M2-6 不新增 JSON 产出

**问题**:下游除 Autoware(消费 `.osm`)外,还有自研路径规划算法,采用 osm+json 记录方式,用户提出这是待厘清的架构问题。

**裁决(已与用户确认)**:自研算法消费的 JSON **复用 M2-1 已产出的 `revision_snapshot.content`**(规范化快照 JSON,含 `features`/`relations`/`source`),不需要 `MapPackage` 额外产出一份独立的 JSON manifest。`MapPackage` 只需在返回体/表里带上 `validationRunId`(可反查对应 `RevisionSnapshotEntity`),自研算法据此定位到同一份构建输入。

**理由**:构建 `.osm` 与自研算法用的 JSON 本就该是"同一份输入"的两种表现形式(否则会出现"校验通过的内容"与"自研算法实际用的内容"不一致的哈希链断裂风险,类比 V4 迁移注释里对 `revision_snapshot` 存整份内容而非只存哈希的理由)。CLAUDE.md"最终交付格式是 Lanelet2 `.osm` + 已签名地图包清单"这条冻结决策不受影响——自研算法读的是校验阶段已存在的快照,不是 `MapPackage` 新增的"发布格式"。

**代价若错**:若未来自研算法路线出现快照 JSON 无法满足的结构性需求(如需要拓扑缝合后的路网结构、非对象级数据),需要重新评估是否要给 `MapPackage` 增加独立 JSON 产出环节。这是一个开放问题,已记入项目记忆,不在 M2-6 范围内预先设计。

## 4. 数据模型

### 4.1 `V5__package_module.sql`

```sql
-- map_package:一次构建产出的候选包(未签名,签名/审批见 M3)。
--
-- status 语义(仅两态,与 validation_run 的四态不同——见裁决 R3):
--   READY   构建成功,osm_object_key/lanelet2_sha256 非空
--   FAILED  map-worker 返回非空 issues(LL2-4xx 业务失败),osm_object_key/lanelet2_sha256 为 NULL
-- 系统故障(map-worker 不可达/超时/5xx)不落此表,见 PackageService 裁决。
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

-- 幂等约束核心(裁决 R3 的落地):一个 ValidationRun 最多一条候选包记录。
-- 重复构建请求先查这条唯一索引命中的行直接返回,不重新调 map-worker。
CREATE UNIQUE INDEX idx_map_package_validation_run ON map_package (validation_run_id);
```

### 4.2 与既有表的关系

```
map_revision ──┐
               ├── validation_run ──┬── validation_issue(校验期问题,GEO/TOPO/BIZ/LL2-4xx 前置检查)
point_cloud_   │                    │
  asset ───────┘                    └── map_package(本规格新增,构建期问题内联 issues_json)
                                          │
                                          └── (M3 追加 signature/approved_by/approved_at 列)
```

`map_package` 不直接引用 `revision_snapshot`——通过 `validation_run_id → validation_run.snapshot_id` 间接可达,不冗余存 `snapshot_id`(避免两个外键指向同一份数据产生不一致风险)。

## 5. 模块设计

### 5.1 `validation/MapWorkerClient.java`(扩展,非新建)

```java
public BuildResponse build(BuildRequest request) {
    // 与 validate() 同构:MDC 取 traceId → POST /internal/build → header X-Trace-Id
    // → 同一套三层异常转译(HttpServerErrorException|HttpClientErrorException
    //   / ResourceAccessException / RestClientException → 统一 MapWorkerCallException)
}
```

### 5.2 `validation/BuildRequest.java` / `BuildResponse.java`(新建,独立定义,不复用 MapWorkerRequest/Response 内部 record——裁决见下)

**裁决 R6**:`BuildRequest`/`BuildResponse` 的 `PointCloudMeta`/`Issue`/`Anchor` 内部 record 各自独立定义,不跨 record 引用 `MapWorkerRequest.PointCloudMeta` 等既有类型。理由:两组内部 record 结构相同但语义上属于不同契约(`validate` vs `build`),跨引用会让 `BuildRequest` 隐式依赖 `MapWorkerRequest` 的存在,未来任一方新增字段(如 `validate` 独有的字段)会互相干扰。与 map-worker 侧 Python 的 `PointCloudMeta`/`BoundingBox` 各自独立定义风格一致。

```java
public record BuildRequest(
        UUID snapshotId,
        String snapshotContent,
        PointCloudMeta pointCloudMeta,
        UUID validationRunId) {

    public record PointCloudMeta(int srid, Origin origin, String sha256, BoundingBox boundingBox) {}
    public record Origin(double x, double y, double z) {}
    public record BoundingBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}
}

public record BuildResponse(String osmObjectKey, String lanelet2Sha256, List<Issue> issues) {

    public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {}
    public record Anchor(double x, double y, double z) {}

    /** 是否存在构建失败问题(LL2-4xx 恒为 BLOCKING,非空即失败)。 */
    public boolean hasIssues() {
        return issues != null && !issues.isEmpty();
    }
}
```

### 5.3 `package/MapPackageEntity.java`(新建)

照抄 `ValidationRunEntity` 的 `Persistable<UUID>` + `@PersistenceCreator` 写法(本表只 `INSERT` 不 `UPDATE`,与既有两个实体风格一致,便于团队认知统一)。字段与 4.1 节表定义一一对应。

### 5.4 `package/MapPackageRepository.java`(新建)

```java
public interface MapPackageRepository extends CrudRepository<MapPackageEntity, UUID> {
    Optional<MapPackageEntity> findByValidationRunId(UUID validationRunId);
}
```

`findByValidationRunId` 同时服务幂等检查(`PackageService.build`)和查询端点(`PackageService.getByValidationRunId`)。

### 5.5 `package/PackageService.java`(新建,平行于 ValidationService——裁决 R2)

```java
@Service
public class PackageService {

    // 注入:MapPackageRepository, ValidationRunRepository, RevisionSnapshotRepository,
    //      AssetService, ManifestService, MapWorkerClient, ObjectMapper

    @Transactional
    public MapPackage build(UUID validationRunId) {
        // 1. 幂等检查:findByValidationRunId 命中则直接返回(不重新调 worker)
        // 2. 读 ValidationRun,校验 status == PASSED(否则抛 ApiException 400 VALIDATION_RUN_NOT_PASSED)
        // 3. 读 RevisionSnapshot(按 ValidationRun.snapshotId)
        // 4. 读 PointCloudAsset(按快照 source 段 assetId)取 sha256
        // 5. 读 manifest 包围盒(同 ValidationService.buildWorkerRequest 的读法,独立实现)
        // 6. 组 BuildRequest,同步调 mapWorkerClient.build(...)
        //    → MapWorkerCallException / 其它未预见异常:直接向上抛(不落库,裁决 R3)
        // 7. worker 正常返回 BuildResponse:
        //    issues 非空 → 落 status=FAILED 行,osm_object_key/lanelet2_sha256=null,issues_json=序列化(issues)
        //    issues 为空 → 落 status=READY 行,osm_object_key/lanelet2_sha256=响应值,issues_json=null
        // 8. 整个 6-7 步是单次 HTTP + 单次 INSERT,@Transactional 足够,
        //    不需要 ValidationService 那样的 TransactionTemplate 分两段
        //    (PackageModule 没有"先占位再回填"的需求)
    }

    public MapPackage getByValidationRunId(UUID validationRunId) {
        // findByValidationRunId 未命中 → ApiException(MAP_PACKAGE_NOT_FOUND, 404)
    }
}
```

### 5.6 `package/PackageController.java`(新建)

```java
@RestController
@RequestMapping("/api/v1")
public class PackageController {

    @PostMapping("/validation-runs/{validationRunId}/build")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public MapPackage build(@PathVariable UUID validationRunId) {
        return packageService.build(validationRunId);
    }

    @GetMapping("/validation-runs/{validationRunId}/package")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapPackage getPackage(@PathVariable UUID validationRunId) {
        return packageService.getByValidationRunId(validationRunId);
    }
}
```

**路径设计**:`GET` 用 `/validation-runs/{id}/package`(单数,一对一)而非 `/map-packages/{packageId}`——幂等约束已保证一个 `ValidationRun` 最多一个 `MapPackage`,按 `validationRunId` 直接查更符合"构建产出是校验运行的附属产物"语义,不需要额外向前端暴露独立的 `packageId` 路由。

**查不到候选包的处理**:统一 404(`MAP_PACKAGE_NOT_FOUND`),不用"200 + 空 body"或在 `status` 枚举里加第三态(如 `NOT_BUILT`)。404 语义清晰(资源不存在),`status` 枚举保持二态干净。

### 5.7 `contracts.ErrorCode` 新增

- `VALIDATION_RUN_NOT_PASSED`(400):构建请求指向的 `ValidationRun` 不是 `PASSED` 状态。
- `MAP_PACKAGE_NOT_FOUND`(404):查询的 `ValidationRun` 尚未构建过候选包,或 `ValidationRun` 本身不存在(两种情况合并为同一错误码,前端统一按"还没构建"处理)。

### 5.8 openapi 契约(`packages/contracts/openapi/studio-api.yaml` 新增)

```yaml
paths:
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
          schema: { type: string, format: uuid }
      responses:
        "200":
          description: 候选包(READY 或 FAILED)
          content:
            application/json:
              schema: { $ref: "#/components/schemas/MapPackage" }
        "400":
          description: ValidationRun 不是 PASSED 状态
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/NotFound" }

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
          schema: { type: string, format: uuid }
      responses:
        "200":
          description: 候选包详情
          content:
            application/json:
              schema: { $ref: "#/components/schemas/MapPackage" }
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/NotFound" }

components:
  schemas:
    MapPackageIssue:
      type: object
      required: [code, severity, message]
      properties:
        code: { type: string }
        severity: { type: string, enum: [BLOCKING] }   # LL2-4xx 恒为 BLOCKING,无 WARNING 语义
        message: { type: string }

    MapPackage:
      type: object
      required: [id, validationRunId, revisionId, status, pointCloudSha256, ruleSetVersion, createdAt]
      properties:
        id: { type: string, format: uuid, readOnly: true }
        validationRunId: { type: string, format: uuid }
        revisionId: { type: string, format: uuid }
        status: { type: string, enum: [READY, FAILED] }
        osmObjectKey:
          type: string
          nullable: true
          description: "s3:// 对象键,FAILED 时为 null"
        lanelet2Sha256: { type: string, nullable: true }
        pointCloudSha256: { type: string, description: "哈希链一环" }
        ruleSetVersion: { type: string }
        issues:
          type: array
          items: { $ref: "#/components/schemas/MapPackageIssue" }
          description: "LL2-4xx 问题列表,status=READY 时为空数组"
        createdAt: { type: string, format: date-time, readOnly: true }
```

## 6. 测试矩阵

| # | 场景 | 期望 |
|---|---|---|
| 1 | `ValidationRun.status=PASSED`,首次构建 | `MapPackage.status=READY`,`osmObjectKey`/`lanelet2Sha256` 非空,`issues=[]` |
| 2 | 同一 `validationRunId` 重复调用构建端点 | 第二次直接返回第一次的记录,`MapWorkerClient.build()` 不被再次调用(幂等) |
| 3 | map-worker 返回非空 `issues`(LL2-4xx) | `MapPackage.status=FAILED`,`osmObjectKey`/`lanelet2Sha256` 为 `null`,`issues` 非空 |
| 4 | `FAILED` 后重复调用构建端点 | 直接返回已有 `FAILED` 记录,不重新调 map-worker(FAILED 也纳入幂等,裁决 R3 述及) |
| 5 | `ValidationRun.status != PASSED`(如 `RUNNING`/`BLOCKED`) | 400 `VALIDATION_RUN_NOT_PASSED`,不调 map-worker |
| 6 | `validationRunId` 不存在 | 404 |
| 7 | map-worker 不可达/超时 | 500,`map_package` 表不新增行(可通过后续重试验证:再次调用会走完整流程) |
| 8 | `GET .../package`,已构建 | 200,返回 `MapPackage`(READY 或 FAILED 均可查) |
| 9 | `GET .../package`,未构建过 | 404 `MAP_PACKAGE_NOT_FOUND` |
| 10 | 角色矩阵:非 `MAP_EDITOR` 调 `POST .../build` | 403 |
| 11 | 角色矩阵:`SYSTEM_WORKER` 调 `GET .../package` | 200(读权限开放) |
| 12 | 哈希链完整性:`MapPackage.pointCloudSha256` 与构建时刻 `PointCloudAsset.sha256` 一致 | 相等 |

## 7. 依赖变更

无新增第三方依赖。`MapWorkerClient`/`MapWorkerConfig` 直接复用(裁决见 5.1)。`packages/contracts` 生成流程(openapi → Java/TS 类型)沿用既有脚本,无需改动生成器本身。

## 8. M2-6 / M3 边界

- **M2-6 交付**:`map_package` 表(仅 M2-6 所需列)、构建触发/查询端点、`MapWorkerClient.build()`、openapi `MapPackage` schema。
- **M3 承接**:`ALTER TABLE map_package ADD COLUMN signature/approved_by/approved_at`;`ApprovalModule`(审批记录、角色校验);`deployment_job` 表与状态机;Release Agent 与 Autoware 加载回执。
- **交接契约**(供 M3 阅读):`map_package.status=READY` 且 `osm_object_key`/`lanelet2_sha256` 非空,是 M3 审批流程"可被批准"的候选包的充分必要前提;M3 不应绕过本模块自行拼装候选包记录。
