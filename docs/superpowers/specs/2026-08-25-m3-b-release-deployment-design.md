# M3-B 发布与机器人交付 — 设计规格

> **状态**:草案,待用户审阅
> **前置**:M3-A 审批闭环已交付(master `861d98c`)。M3-A 交接面见 `2026-08-24-m3-a-approval-module-design.md` 第 11 节。
> **里程碑**:M3 的后半段。蓝图第 8.2 节"构建与发布顺序"步骤 6-7 是本规格的主线。

## 1. 范围与边界

### 1.1 本规格交付(M3-B)

- **release-agent**:新建 Spring Boot 3 + Java 21 独立服务(`services/release-agent/`),无状态执行器——验签、安装、调机器人网关、返回结果。
- **GatewayModule**(studio-api 内):`deployment_job` 表(V7 迁移)、工单状态机、`POST /deployment-jobs` 建单、`GET /deployment-jobs/{id}` 查状态、`POST /gateway/deployment-receipts` 接收回执(幂等)。
- **会话状态机**:新增 `APPROVED → DEPLOYING` 与 `DEPLOYING → DELIVERED` / `DEPLOYING → ROLLBACK_REQUESTED → FAILED` 推进点(枚举对齐蓝图原始命名)。
- **RobotGatewayAdapter** 接口 + **FakeGatewayAdapter** 实现(可注入成功/加载失败/超时三种回执)。
- **自动回滚**:路径级原子切换(模拟),`deployment_job` 记录 `previous_stable_package_id`,失败时软链指回。
- **manifest 字段扩展**:`autowareCompatibility` 字段 + `schemaVersion` 升至 `"1.1"`。

### 1.2 不在本规格范围

- 真实 ROS 1 / Autoware 适配器(留 `RobotGatewayAdapter` 接口 + TODO,M3-B 之后接入)。
- release-agent 持久状态机(它无状态,崩溃由 studio-api 超时兜底)。
- 多机器人灰度发布、车队管理(V2 版本规划)。
- APP(Android 部署端)UI——本规格只交付 studio-api 的工单/回执 HTTP 契约,APP 消费方不在本仓库。

### 1.3 冻结约束核查(不可违反)

| 蓝图/CLAUDE.md 约束 | 本规格如何遵守 |
|---|---|
| release-agent 必须与 studio-api 分进程/分容器(9.4) | 新建独立 Maven 模块 + 独立容器 |
| 发布权仅属于 APP/交付审批端,Web 无发布按钮 | `POST /deployment-jobs` 仅 `DEPLOYMENT_MANAGER` 角色;studio-web 不实现发布 UI |
| Web 不直连机器人或 ROS 1 计算图 | 机器人交互全在 release-agent 侧;studio-api 只经 HTTP 与 release-agent 通信 |
| 哈希链可追溯 | release-agent 验签后校验实际安装文件哈希 == manifest 声明 |
| 发布工单绑定唯一 MapPackage + 唯一回滚源 | `deployment_job` 唯一索引约束 |
| 系统故障不持久半条记录 | release-agent 安装失败回滚;studio-api 超时判 FAILED(经 ROLLBACK_REQUESTED 中间态) |
| 测试密钥可入库 | release-agent 测试用 M3-A 已有的测试公钥 |

## 2. 现状与缺口

### 2.1 现有(M3-A 交付的可消费物)

| 交接物 | 位置 | M3-B 如何消费 |
|---|---|---|
| 已签名授权 | `map_approval` 生效行(`manifest_json` + `signature` + `signing_key_id`) | release-agent 验签后据此安装 |
| 验签公钥 | `hdmap.signing.public-key` 配置项 | 分发给 release-agent(同名配置) |
| 会话状态 `APPROVED` | `map_session.status` | `DEPLOYING` 迁移的前置状态 |
| manifest 的 `robotModel`/`coordinateReference` | manifest 字段 | 安装目标与坐标基准校验 |
| `ManifestSigner.verify` | `approval/ManifestSigner.java:74`(测试用静态方法) | release-agent 按同款逻辑实现(直接搬) |
| `map_package.osm_object_key` | S3 key(`s3://lanelet2/{runId}/{snapId}.osm`) | release-agent 拉取实际 `.osm` 文件 |
| `ROBOT_GATEWAY` 角色 | JWT 角色(M0) | 回执端点鉴权复用 |
| `DEPLOYMENT_MANAGER` 角色 | JWT 角色(M0) | 建单端点鉴权 |

### 2.2 缺口(全部需新建)

| 项 | 现状 |
|---|---|
| `services/release-agent/` 服务 | 不存在 |
| `GatewayModule` 类/包 | 不存在;现有 gateway 仅资产登记+manifest 回写(在 `asset` 包内) |
| `DeploymentJob` 实体/`deployment_job` 表 | 不存在;Flyway 最新 V6 |
| 工单/回执端点 | OpenAPI 无 `/deployment*`、`/receipt*` 任何 path |
| `RobotGatewayAdapter` / `FakeGatewayAdapter` | 不存在 |
| 自动回滚代码 | 不存在 |
| Autoware 加载回执 | 不存在 |

## 3. 数据模型

### 3.1 `deployment_job` 表(V7 迁移)

```sql
-- deployment_job:一次发布工单。绑定唯一 MapPackage + 唯一回滚源。
-- 状态机(对齐蓝图枚举):CREATED → DEPLOYING → {DELIVERED | ROLLBACK_REQUESTED → FAILED}
--   CREATED:            工单已创建,尚未触发 release-agent
--   DEPLOYING:           已 trigger release-agent,等待回执或超时
--   DELIVERED:           release-agent 返回成功,候选包成为新稳定包(成功终态)
--   ROLLBACK_REQUESTED:  加载失败/超时,回滚进行中(软链恢复中,中间态)
--   FAILED:              回滚完成,已恢复上一稳定包(失败终态)
CREATE TABLE deployment_job (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    map_session_id UUID NOT NULL REFERENCES map_session (id),         -- 冗余存,推进会话状态用
    status TEXT NOT NULL,                                              -- CREATED/DEPLOYING/DELIVERED/ROLLBACK_REQUESTED/FAILED
    previous_stable_package_id UUID REFERENCES map_package (id),       -- 回滚源;首次发布为 NULL(无稳定包可恢复)
    current_stable_package_id UUID REFERENCES map_package (id),        -- 成功后指向候选;回滚后指回 previous
    result TEXT,                                                       -- SUCCESS/LOAD_FAILED/TIMEOUT/ROLLBACK_PERFORMED
    receipt_payload TEXT,                                              -- 回执原文(JSON),幂等与审计用
    triggered_at TIMESTAMPTZ,                                         -- trigger release-agent 的时刻
    completed_at TIMESTAMPTZ,                                         -- 收到终结回执或超时判定的时刻
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 蓝图:发布工单绑定唯一 MapPackage。一个候选包最多一条工单。
    CONSTRAINT uk_deployment_job_map_package UNIQUE (map_package_id),
    -- current 指针与状态一致性:
    --   DELIVERED          → current = 候选(= map_package_id)
    --   CREATED/DEPLOYING  → current 为 NULL(尚未确定)
    --   ROLLBACK_REQUESTED → current 为 NULL(正在恢复,临时态)
    --   FAILED             → current = previous(已恢复上一稳定包;首次发布 previous 为 NULL 则 current 亦 NULL)
    CONSTRAINT chk_deployment_job_stable_packages CHECK (
        (status = 'DELIVERED' AND current_stable_package_id = map_package_id)
        OR (status IN ('CREATED','DEPLOYING','ROLLBACK_REQUESTED') AND current_stable_package_id IS NULL)
        OR (status = 'FAILED' AND (current_stable_package_id = previous_stable_package_id
                                   OR (previous_stable_package_id IS NULL AND current_stable_package_id IS NULL)))
    )
);

-- 超时兜底索引:扫 DEPLOYING 工单判定超时
CREATE INDEX idx_deployment_job_status_triggered ON deployment_job (status, triggered_at)
    WHERE status = 'DEPLOYING';
```

### 3.2 数据裁决

1. **一包一工单**:`uk_deployment_job_map_package` 唯一约束保证。重复建单返回既有工单(幂等)。
2. **唯一回滚源**:`previous_stable_package_id` 在工单创建时固化为"当前稳定包",永不改变(即使后续被别的工单覆盖)。
3. **current 指针一致性**:CHECK 约束保证状态与指针一致——DELIVERED 时 current=候选(map_package_id),FAILED 时 current=previous(首次发布 previous 为 NULL 则 current 亦 NULL),ROLLBACK_REQUESTED 中间态 current 暂为 NULL。
4. **回执原文落库**:`receipt_payload` 存原始 JSON,审计可追溯,幂等判断依据。
5. **时间戳**:`triggered_at`(建单时)、`completed_at`(终结时)。

### 3.3 manifest 字段扩展(schemaVersion 1.1)

M3-A 的 `MapPackageManifest` schemaVersion 为 `"1.0"`。M3-B 新增 `autowareCompatibility` 字段并升版本:

```yaml
MapPackageManifest:
  properties:
    schemaVersion:        # "1.1"
    mapPackageId:
    projectId:
    revisionId:
    pointCloudSha256:
    lanelet2Sha256:
    coordinateReference:   # {srid, origin[3]}
    robotModel:
    autowareCompatibility: # 新增:本包验证过的 Autoware 目标版本(如 "autoware.universe 1.0")
    validationRunId:
    validationRuleSetVersion:
    approvedBy:
    approvedAt:
    signature:
```

**向后兼容**:`schemaVersion` 字段区分版本。release-agent 验签时读 `schemaVersion` 决定是否要求 `autowareCompatibility`("1.1" 必填,"1.0" 可空)。**关键**:`autowareCompatibility` 在 manifest 签名范围内(签名覆盖),不可后改。

## 4. 会话状态机扩展

**两条状态线**:工单状态(`deployment_job.status`)记录单次发布流程;会话状态(`map_session.status`)记录该会话整体的发布进度。二者推进时机不同步——工单先于会话创建(CREATED),但会话只在 trigger 成功后才进 DEPLOYING。

### 4.1 新增推进点

| 推进点 | 触发者 | 工单状态转移 | 会话状态转移 |
|---|---|---|---|
| DEPLOY-1 | `DeploymentService.createJob` | (无)→ CREATED | (不变,会话仍 APPROVED) |
| DEPLOY-2 | `DeploymentService.triggerDeploy`(trigger release-agent 成功) | CREATED → DEPLOYING | APPROVED → DEPLOYING |
| DEPLOY-3 | 收到 SUCCESS 回执 | DEPLOYING → DELIVERED | DEPLOYING → DELIVERED |
| DEPLOY-4 | 收到失败回执 / 超时判定 | DEPLOYING → ROLLBACK_REQUESTED → FAILED | DEPLOYING → ROLLBACK_REQUESTED → FAILED |

DEPLOY-4 是两步:先进 ROLLBACK_REQUESTED(回滚进行中),回滚动作完成后进 FAILED(失败终态)。回滚动作在 release-agent 侧完成(软链恢复),studio-api 收到回执或超时判定后,两步转移在单事务内完成(ROLLBACK_REQUESTED 是逻辑中间态,持久化为 FAILED 时不残留 ROLLBACK_REQUESTED)。

`createJob`(DEPLOY-1)与 `triggerDeploy`(DEPLOY-2)在同一 HTTP 请求内顺序执行(5.1 行为步骤 5-6),但对外的"建单"与"触发"语义分离:建单是幂等点(唯一约束),触发是状态推进点。

### 4.2 D-FSM 约束(M3-B 扩展)

- **D-FSM-5**:会话推进到 DEPLOYING 由 `DeploymentService.triggerDeploy` 调 `SessionService.markDeploying` 完成(非 release-agent 直写会话),与 M3-A D-FSM-4 同模式:跨模块会话写入仅经 `SessionService` 命名方法,且工单推进( CREATED→DEPLOYING )与 会话推进( APPROVED→DEPLOYING )在同一事务。
- **D-FSM-6**:回滚是**安装层面 + 工单层面**的,不是会话层面的。会话状态单调推进(APPROVED→DEPLOYING→DELIVERED 或 ROLLBACK_REQUESTED→FAILED),一旦进 DEPLOYING 不退回 APPROVED。会话状态记录"发布流程走到哪",不记录"当前机器人装的是哪个包"——后者由 `current_stable_package_id` 指针表达。这与 M3-A D-FSM-3(拒绝不回退会话)一致。
- **D-FSM-7**:发布失败(会话 FAILED)后,要重新发布需走**新流程**:重新编辑 → 重新校验 → 重新构建 → 重新审批(产生新 `map_package` + 新 approval)→ 新建 deployment_job。会话从 FAILED 重新进入编辑链路:`SessionService.markReadyForApproval` 放宽接受 `FAILED`(类似 M3-A 放宽 `markEditingStarted` 接受 READY_FOR_APPROVAL),使 FAILED 会话能重新校验/构建。注意:这不意味着 FAILED → APPROVED 的直接转移,而是 FAILED → EDITING(重新走 validate/build/approve)。

## 5. API 契约

### 5.1 `POST /api/v1/deployment-jobs`(建单+触发发布)

- **角色**:`DEPLOYMENT_MANAGER`
- **请求体**:`{ "mapPackageId": "<uuid>" }`
- **行为**:
  1. 校验 map_package 存在且 status=READY
  2. 校验存在 APPROVED 生效决议(`map_approval` 生效行,带签名)
  3. 校验会话状态 = APPROVED(D-FSM-6 前置)
  4. 固化 `previous_stable_package_id`(查询当前稳定包:最近的 DELIVERED 工单的 `current_stable_package_id`,若无则 NULL)
  5. 插入 deployment_job(CREATED),唯一约束保证幂等
  6. trigger release-agent(HTTP),成功后推进 工单 DEPLOYING + 会话 DEPLOYING(D-FSM-2,同事务)
- **响应**:`DeploymentJob` DTO(id, status, mapPackageId, previousStablePackageId, triggeredAt, ...)

### 5.2 `GET /api/v1/deployment-jobs/{id}`(查工单状态)

- **角色**:`DEPLOYMENT_MANAGER`、`SYSTEM_WORKER`
- **响应**:`DeploymentJob` DTO(含 status、result、receiptPayload)

### 5.3 `POST /api/v1/gateway/deployment-receipts`(接收回执,幂等)

- **角色**:`ROBOT_GATEWAY`(release-agent 回调时用此角色的令牌)
- **请求体**:
  ```json
  {
    "deploymentJobId": "<uuid>",
    "result": "SUCCESS | LOAD_FAILED | TIMEOUT",
    "payload": { ... }          // 回执原文,落 receipt_payload
  }
  ```
- **行为**:
  1. 幂等:若工单已终结(DELIVERED/FAILED),返回现有状态(不重复处理)
  2. SUCCESS → 工单 DELIVERED + current_stable_package_id = 候选包 + 会话 DELIVERED(DEPLOY-3)
  3. LOAD_FAILED/TIMEOUT → 工单 ROLLBACK_REQUESTED→FAILED + current 指回 previous + 会话 ROLLBACK_REQUESTED→FAILED(DEPLOY-4)
- **幂等键**:`deploymentJobId` + 工单状态(已终结则跳过)

### 5.4 新增 ErrorCode

| Code | HTTP | 场景 |
|---|---|---|
| `DEPLOYMENT_NOT_ALLOWED` | 409 | 包非 READY / 无 APPROVED 决议 / 会话非 APPROVED |
| `DEPLOYMENT_JOB_NOT_FOUND` | 404 | 工单不存在 |
| `DEPLOYMENT_ALREADY_FINALIZED` | 409 | 工单已终结(DELIVERED/FAILED),重复回执/重复 trigger |

## 6. release-agent 服务

### 6.1 职责(无状态执行器)

每次 `POST /deploy`(由 studio-api trigger)携带 `{deploymentJobId, mapPackageId, previousStablePackageId, manifestJson, signature, signingKeyId}`,release-agent:

1. **验签**:用配置的 `hdmap.signing.public-key` 对 `manifestJson` UTF-8 字节做 Ed25519 verify(直接搬 `ManifestSigner.verify` 逻辑,不重新序列化——规避跨环境漂移)。验签失败 → 返回 `LOAD_FAILED`(不安装)。
2. **哈希链校验**:从对象存储拉取 `map_package.osm_object_key` 指向的 `.osm`,计算 SHA256,校验 == manifest.lanelet2Sha256。不一致 → `LOAD_FAILED`。
3. **原子安装**(路径级模拟):
   - 写候选包到新路径 `/var/maps/<jobId>.osm`(容器内虚拟路径)
   - 更新软链 `/var/maps/current.osm` → 新路径(原子 rename)
4. **触发 Autoware 加载检查**:调用 `RobotGatewayAdapter.load(mapPackageId)`
   - 返回 `OK` → 安装提交(保留候选,记录新稳定路径)
   - 返回 `LOAD_FAILED` 或 `TIMEOUT` → 回滚:软链指回 `previousStablePackageId` 的路径
5. **回传回执**:HTTP 调 studio-api `POST /gateway/deployment-receipts`(ROBOT_GATEWAY 令牌)

### 6.2 模块结构

```
services/release-agent/
├── pom.xml                          # Spring Boot 3 + Java 21,依赖 contracts 包(验签复用)
├── src/main/java/com/hdmapstudio/releaseagent/
│   ├── ReleaseAgentApplication.java
│   ├── deploy/
│   │   ├── DeployController.java        # POST /deploy(trigger 入口)
│   │   ├── DeployService.java           # 验签+哈希校验+安装+调网关+回传
│   │   ├── ManifestVerifier.java        # Ed25519 验签(搬 ManifestSigner.verify)
│   │   ├── PackageInstaller.java        # 路径级原子安装+回滚(软链)
│   │   └── ReceiptReporter.java         # HTTP 回调 studio-api
│   ├── gateway/
│   │   ├── RobotGatewayAdapter.java     # 接口 + 真实协议 TODO
│   │   └── FakeGatewayAdapter.java      # 成功/加载失败/超时三种回执(可注入)
│   └── config/
│       └── ReleaseAgentConfig.java      # public-key / studio-api URL / 超时
└── src/test/...
```

### 6.3 FakeGatewayAdapter

```java
public interface RobotGatewayAdapter {
    /** 触发机器人加载地图,返回结果。真实实现见 TODO(ROS 1 / Autoware 协议未定义)。 */
    LoadResult load(UUID mapPackageId);

    enum Result { OK, LOAD_FAILED, TIMEOUT }
    record LoadResult(Result result, Map<String, Object> payload) {}
}

// 测试/MVP 用:可注入预设结果
@Component
@ConditionalOnProperty(name = "hdmap.gateway.adapter", havingValue = "fake", matchIfMissing = true)
public class FakeGatewayAdapter implements RobotGatewayAdapter {
    // 按 deploymentJobId 或配置注入预设结果
}
```

**真实协议 TODO**:蓝图要求"遇到未定义的机器人网关协议时,创建明确的接口适配器和 TODO"。`RobotGatewayAdapter` 接口即适配器边界,真实实现留 `// TODO M3-B+: 接入真实 ROS 1 / Autoware 加载协议`。

## 7. 错误处理与并发

### 7.1 错误三分法(M3-A 同模式)

| 类型 | HTTP | 处理 |
|---|---|---|
| 请求错误 | 400/404/409 | 包非 READY、无决议、会话非 APPROVED、重复回执 |
| 权限 | 403 | 非 DEPLOYMENT_MANAGER 建单、非 ROBOT_GATEWAY 回执 |
| 系统故障 | 500 | release-agent 不可达、验签密钥不可用、对象存储拉取失败 |

### 7.2 并发处理

- **建单并发**:`uk_deployment_job_map_package` 唯一索引。并发建单第二个撞索引 → catch `DataIntegrityViolationException` → 重查返回既有工单(转幂等,与 M3-A ApprovalService 同模式)。
- **回执并发**:工单已终结(DELIVERED/FAILED)时重复回执 → 幂等返回现有状态。终结判定在事务内 `SELECT ... FOR UPDATE` 工单行后检查 status。
- **trigger 并发**:工单 CREATED → DEPLOYING 的推进在 `SELECT ... FOR UPDATE` 后,保证只 trigger 一次 release-agent。

### 7.3 超时兜底

- `ScheduledTask` 定期扫 `idx_deployment_job_status_triggered`(DEPLOYING 工单)。
- `now() - triggered_at > 超时阈值(默认 60s,可配)` → 判 ROLLBACK_REQUESTED→FAILED + current 指回 previous + 会话 ROLLBACK_REQUESTED→FAILED + `result=TIMEOUT`。
- 不反查 release-agent(它可能崩溃),倾向安全回滚。release-agent 事后若回传成功回执 → 工单已 FAILED,幂等跳过(幂等键:工单已终结)。

## 8. 模块结构

### 8.1 studio-api 新增

```
studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/
├── DeploymentJobEntity.java         # Persistable<UUID> + @PersistenceCreator(同 MapPackageEntity 模式)
├── DeploymentJobRepository.java     # CrudRepository + 自定义查询
├── DeploymentService.java           # 建单/trigger/接收回执/超时判定(状态机主)
├── DeploymentController.java        # POST/GET deployment-jobs + POST receipts
├── DeploymentScheduler.java         # @Scheduled 超时扫描
└── ReleaseAgentClient.java          # HTTP 调 release-agent(类似 MapWorkerClient)
```

### 8.2 studio-api 会话状态机补齐

- `SessionService`:新增 `markDeploying` / `markDelivered` / `markFailed`(对应会话 DEPLOYING/DELIVERED/FAILED),同 M3-A `markReadyForApproval` 模式(仅当前置状态匹配才推进)。ROLLBACK_REQUESTED 是 DEPLOY-4 内的瞬时中间态,在会话侧不单独持久化(工单侧亦最终落 FAILED),故不新增 `markRollbackRequested`。
- `markReadyForApproval` 放宽接受 `FAILED`(D-FSM-7,允许重新发布)。
- `SessionStatus` 契约枚举蓝图已含 `DEPLOYING`/`DELIVERED`/`FAILED`/`ROLLBACK_REQUESTED`(M0 起定义),无需新增——M3-B 仅实现这些已有值的转移逻辑。

## 9. 测试矩阵

### 9.1 release-agent 单元测试

| 用例 | 覆盖 |
|---|---|
| 验签通过 + 哈希链一致 → 安装成功 | ManifestVerifier + PackageInstaller |
| 验签失败 → 不安装,返回 LOAD_FAILED | 篡改 signature |
| 哈希链不一致 → 不安装,返回 LOAD_FAILED | 篡改 .osm 内容 |
| 加载 OK → 候选成为新稳定 | FakeGatewayAdapter 注入 OK |
| 加载失败 → 回滚软链指回 previous | FakeGatewayAdapter 注入 LOAD_FAILED |
| 超时 → 回滚 | FakeGatewayAdapter 注入 TIMEOUT |

### 9.2 studio-api DeploymentService 单元测试

| 用例 | 覆盖 |
|---|---|
| 建单成功(包 READY + 有 APPROVED 决议 + 会话 APPROVED) | 四道前置门禁 |
| 包非 READY → DEPLOYMENT_NOT_ALLOWED | 门禁 |
| 无 APPROVED 决议 → DEPLOYMENT_NOT_ALLOWED | 门禁 |
| 会话非 APPROVED → DEPLOYMENT_NOT_ALLOWED | 门禁 |
| 重复建单(同 mapPackageId)→ 返回既有工单 | 幂等 |
| 成功回执 → 工单 DELIVERED + 会话 DELIVERED | 状态推进 |
| 失败回执 → 工单 ROLLBACK_REQUESTED→FAILED + current 指回 previous | 回滚 |
| 重复回执(已终结)→ 幂等返回 | 回执幂等 |
| 超时判定 → ROLLBACK_REQUESTED→FAILED | 超时兜底 |

### 9.3 studio-api 端到端集成测试

| 用例 | 覆盖 |
|---|---|
| DEPLOYMENT_MANAGER 建单 → release-agent(MockBean)成功 → DELIVERED 端到端 | 全链路 |
| 注入加载失败 → 自动回滚 → FAILED + 回执 | 回滚演练(蓝图验收剧本) |
| 注入超时 → 超时判定 FAILED | 超时兜底 |
| MAP_EDITOR 建单 → 403 | 权限 |
| 无令牌 → 401 | 权限 |
| ROBOT_GATEWAY 回执端点鉴权 | 回执角色 |

### 9.4 V7 迁移 + 状态机测试

- FlywayMigrationTest:deployment_job 表存在 + CHECK 约束。
- SessionStateMachineTest:三个新推进点(markDeploying/markDelivered/markFailed)幂等性 + FAILED 可重新 markReadyForApproval(D-FSM-7)。

## 10. 退出条件(M3-B 验收)

1. `services/release-agent/` 独立服务存在、独立容器启动、独立 `mvn test` 绿。
2. `deployment_job` 工单状态机端到端:CREATED → DEPLOYING → DELIVERED(成功路径)。
3. 蓝图验收剧本"故意失败后的自动回滚演练"通过:加载失败 → 自动回滚 → FAILED + 可读回执(回执原文落 `receipt_payload`)。
4. 超时兜底:DEPLOYING 工单超时未回执 → FAILED(经 ROLLBACK_REQUESTED)。
5. release-agent 验签失败(篡改 signature/哈希链)→ 不安装,返回 LOAD_FAILED。
6. 哈希链贯通:release-agent 校验实际 `.osm` SHA256 == manifest.lanelet2Sha256。
7. manifest schemaVersion 1.1 + `autowareCompatibility` 字段在签名范围内。
8. 权限:`POST /deployment-jobs` 仅 DEPLOYMENT_MANAGER;`POST /gateway/deployment-receipts` 仅 ROBOT_GATEWAY;403/401 覆盖。
9. release-agent 与 studio-api 分进程/分容器(Compose 独立 service)。

## 11. 对后续的交接面

- `RobotGatewayAdapter` 接口已定义,真实 ROS 1 / Autoware 协议实现留 TODO(M3-B 之后)。
- `deployment_job.previous_stable_package_id` 回滚源语义,供未来车队灰度扩展(V2)。
- release-agent 的 `ManifestVerifier` 与 studio-api 的 `ManifestSigner` 共享同一 Ed25519 验签逻辑,公钥配置项同名 `hdmap.signing.public-key`。

## 12. Docker Compose

`infra/compose/` 新增 release-agent service,独立容器,与 studio-api 同网络。studio-api 经 service name `release-agent` 访问;release-agent 经 `studio-api` 回调。
