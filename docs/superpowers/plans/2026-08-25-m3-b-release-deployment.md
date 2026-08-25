# M3-B 发布与机器人交付 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 M3 里程碑后半段——release-agent 独立服务验签安装、studio-api 的 GatewayModule 发布工单与回执、自动回滚与超时兜底,打通"审批→发布→机器人加载→回执→回滚"闭环。

**Architecture:** studio-api 主状态机(deployment_job 工单 + 回执幂等 + 超时判定);release-agent 无状态执行器(Spring Boot 独立服务,验签 + 哈希校验 + 原子安装 + 调网关 + 回传)。两者经 HTTP 通信,分进程分容器。仅 FakeGatewayAdapter(成功/加载失败/超时),真实 ROS/Autoware 协议留 TODO 接口。

**Tech Stack:** Spring Boot 3 / Java 21 / Spring Data JDBC / PostgreSQL+PostGIS / Flyway / openapi-generator 7.8.0 / Mockito / Testcontainers。

**Spec:** `docs/superpowers/specs/2026-08-25-m3-b-release-deployment-design.md`(本计划从该 spec 展开,冲突以 spec 为准)

## Global Constraints

- **合约先行**:所有 DTO/枚举由 `packages/contracts/openapi/studio-api.yaml` 经 openapi-generator 生成到 `com.hdmapstudio.studioapi.contracts`,禁止手写重复类型。release-agent 复用同一 OpenAPI 生成的 manifest/回执 DTO。
- **SessionStatus 枚举蓝图已含** `DEPLOYING`/`DELIVERED`/`FAILED`/`ROLLBACK_REQUESTED`(M0 定义),M3-B 仅实现转移逻辑,不新增枚举值。
- **release-agent 分进程/分容器**:新建 `services/release-agent/` Maven 模块,独立 `pom.xml`、独立容器、独立 `mvn test`。Ed25519 验签逻辑从 studio-api 的 `ManifestSigner.verify` 搬过来(同款,直接对 manifest_json UTF-8 字节验签,不重新序列化)。
- **状态机推进仅经 SessionService 命名方法**:跨模块会话写入遵循 M3-A D-FSM-4 模式,工单推进与会在同一事务。
- **私钥安全**:release-agent 只持有公钥(`hdmap.signing.public-key`,与 studio-api 同名配置项),无私钥。
- **回滚深度**:路径级原子切换(容器内虚拟路径软链 `/var/maps/current.osm` + `previous_stable_package_id` 指针)。不接真实 Autoware。
- **超时策略**:DEPLOYING 工单超 60s 未回执 → 直接判 FAILED(经 ROLLBACK_REQUESTED),不反查 release-agent。
- **autowareCompatibility**:M3-B 填固定占位值 `"autoware.universe 1.0-mvp"`,由 PackageService 构建时写入 manifest,在签名范围内。
- **简体中文**:所有代码注释、commit message、文档用简体中文。

## 文件结构

### studio-api 新增/修改

| 文件 | 类型 | 责任 |
|---|---|---|
| `packages/contracts/openapi/studio-api.yaml` | 修改 | 新增 DeploymentJob/DeploymentReceiptRequest DTO、DeploymentResult 枚举、3 个 ErrorCode、3 个 path、autowareCompatibility 字段 |
| `services/studio-api/src/main/resources/db/migration/V7__deployment_module.sql` | 新增 | deployment_job 表(CHECK + 唯一索引) |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentJobEntity.java` | 新增 | Persistable<UUID> + @PersistenceCreator(同 MapPackageEntity/ApprovalEntity) |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentJobRepository.java` | 新增 | CrudRepository + 自定义查询 |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentService.java` | 新增 | 建单/trigger/接收回执/超时判定(状态机主) |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentController.java` | 新增 | POST/GET deployment-jobs + POST receipts |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/ReleaseAgentClient.java` | 新增 | HTTP 调 release-agent(类似 MapWorkerClient) |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentScheduler.java` | 新增 | @Scheduled 超时扫描 |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java` | 修改 | 新增 markDeploying/markDelivered/markFailed;markReadyForApproval 放宽接受 FAILED |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java` | 修改 | buildManifest 写入 autowareCompatibility |
| `services/studio-api/src/main/java/com/hdmapstudio/studioapi/SecurityConfig.java` | 修改 | 放行 deployment 路径(已有 JWT 过滤器统一处理,仅需确认) |
| `services/studio-api/src/test/java/.../deployment/DeploymentServiceTest.java` | 新增 | 单元测试 |
| `services/studio-api/src/test/java/.../deployment/DeploymentApiIntegrationTest.java` | 新增 | 端到端集成测试 |
| `services/studio-api/src/test/java/.../FlywayMigrationTest.java` | 修改 | deployment_job 表存在 + CHECK 约束 |
| `services/studio-api/src/test/java/.../session/SessionStateMachineTest.java` | 修改 | 三个新推进点 + FAILED 可重新 markReadyForApproval |
| `services/studio-api/src/test/resources/application-test.yml` | 修改 | release-agent URL 配置(指向 Mock 或测试) |

### release-agent 新建

| 文件 | 类型 | 责任 |
|---|---|---|
| `services/release-agent/pom.xml` | 新增 | Spring Boot 3 + Java 21,依赖 contracts 生成的 DTO |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/ReleaseAgentApplication.java` | 新增 | 主类 |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/deploy/DeployController.java` | 新增 | POST /deploy(trigger 入口) |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/deploy/DeployService.java` | 新增 | 验签+哈希校验+安装+调网关+回传 |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/deploy/ManifestVerifier.java` | 新增 | Ed25519 验签(搬 ManifestSigner.verify) |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/deploy/PackageInstaller.java` | 新增 | 路径级原子安装+回滚(软链) |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/deploy/ReceiptReporter.java` | 新增 | HTTP 回调 studio-api |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/gateway/RobotGatewayAdapter.java` | 新增 | 接口 + 真实协议 TODO |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/gateway/FakeGatewayAdapter.java` | 新增 | 成功/加载失败/超时三种回执 |
| `services/release-agent/src/main/java/com/hdmapstudio/releaseagent/config/ReleaseAgentConfig.java` | 新增 | public-key / studio-api URL / 超时 |
| `services/release-agent/src/main/resources/application.yml` | 新增 | 配置 |
| `services/release-agent/src/test/java/.../*Test.java` | 新增 | 单元测试 |
| `services/release-agent/src/test/resources/application-test.yml` | 新增 | 测试密钥(复用 studio-api 测试公钥) |
| `infra/compose/docker-compose.yml` | 修改 | 新增 release-agent service |

---

## Task 1: 契约扩展 + V7 迁移

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Create: `services/studio-api/src/main/resources/db/migration/V7__deployment_module.sql`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`

**Interfaces:**
- Produces: `DeploymentJob` DTO、`DeploymentReceiptRequest` DTO、`DeploymentResult` 枚举、3 个 ErrorCode(DEPLOYMENT_NOT_ALLOWED/DEPLOYMENT_JOB_NOT_FOUND/DEPLOYMENT_ALREADY_FINALIZED)、3 个 path、`MapPackageManifest.autowareCompatibility` 字段、`deployment_job` 表。

- [ ] **Step 1: 扩展 OpenAPI 契约**

在 `studio-api.yaml` 的 `components/schemas` 新增(放在 ErrorCode 之后):

```yaml
    DeploymentResult:
      type: string
      description: 发布执行结果(回执)
      enum:
        - SUCCESS
        - LOAD_FAILED
        - TIMEOUT

    DeploymentJob:
      type: object
      description: 发布工单
      properties:
        id:
          type: string
          format: uuid
          readOnly: true
        mapPackageId:
          type: string
          format: uuid
        mapSessionId:
          type: string
          format: uuid
          readOnly: true
        status:
          $ref: "#/components/schemas/DeploymentJobStatus"
          readOnly: true
        previousStablePackageId:
          type: string
          format: uuid
          nullable: true
          readOnly: true
        currentStablePackageId:
          type: string
          format: uuid
          nullable: true
          readOnly: true
        result:
          $ref: "#/components/schemas/DeploymentResult"
          nullable: true
          readOnly: true
        triggeredAt:
          type: string
          format: date-time
          nullable: true
          readOnly: true
        completedAt:
          type: string
          format: date-time
          nullable: true
          readOnly: true
        createdAt:
          type: string
          format: date-time
          readOnly: true

    DeploymentJobStatus:
      type: string
      description: 发布工单状态机
      enum:
        - CREATED
        - DEPLOYING
        - DELIVERED
        - ROLLBACK_REQUESTED
        - FAILED

    CreateDeploymentJobRequest:
      type: object
      required: [mapPackageId]
      properties:
        mapPackageId:
          type: string
          format: uuid

    DeploymentReceiptRequest:
      type: object
      required: [deploymentJobId, result]
      properties:
        deploymentJobId:
          type: string
          format: uuid
        result:
          $ref: "#/components/schemas/DeploymentResult"
        payload:
          type: object
          additionalProperties: true
          nullable: true
```

在 `ErrorCode` 枚举末尾(INTERNAL_ERROR 之前)新增:

```yaml
        - DEPLOYMENT_NOT_ALLOWED
        - DEPLOYMENT_JOB_NOT_FOUND
        - DEPLOYMENT_ALREADY_FINALIZED
```

在 `MapPackageManifest` schema 的 `robotModel` 后新增字段:

```yaml
        autowareCompatibility:
          type: string
          description: 本包验证过的 Autoware 目标版本(M3-B 起,schemaVersion 1.1)
```

在 `paths` 新增(放在 approval 端点之后):

```yaml
  /api/v1/deployment-jobs:
    post:
      tags: [deployment]
      summary: 建单并触发发布(DEPLOYMENT_MANAGER)
      operationId: createDeploymentJob
      security:
        - bearerAuth: []
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/CreateDeploymentJobRequest"
      responses:
        "200":
          description: 工单已创建或已存在
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/DeploymentJob"
        "409":
          description: 包非 READY/无 APPROVED 决议/会话非 APPROVED
        "403":
          description: 非 DEPLOYMENT_MANAGER

  /api/v1/deployment-jobs/{deploymentJobId}:
    get:
      tags: [deployment]
      summary: 查工单状态
      operationId: getDeploymentJob
      security:
        - bearerAuth: []
      parameters:
        - name: deploymentJobId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 工单详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/DeploymentJob"
        "404":
          description: 工单不存在

  /api/v1/gateway/deployment-receipts:
    post:
      tags: [deployment]
      summary: 接收发布回执(ROBOT_GATEWAY,幂等)
      operationId: reportDeploymentReceipt
      security:
        - bearerAuth: []
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/DeploymentReceiptRequest"
      responses:
        "200":
          description: 回执已处理或幂等跳过
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/DeploymentJob"
```

- [ ] **Step 2: 验证契约生成**

运行 `cd services/studio-api && mvn generate-sources -q` 确认无报错(生成 DeploymentJob 等 DTO)。

- [ ] **Step 3: 编写 V7 迁移**

创建 `services/studio-api/src/main/resources/db/migration/V7__deployment_module.sql`:

```sql
-- deployment_job:一次发布工单。绑定唯一 MapPackage + 唯一回滚源。
-- 状态机(对齐蓝图枚举):CREATED → DEPLOYING → {DELIVERED | ROLLBACK_REQUESTED → FAILED}
--   CREATED:            工单已创建,尚未触发 release-agent
--   DEPLOYING:           已 trigger release-agent,等待回执或超时
--   DELIVERED:           release-agent 返回成功,候选包成为新稳定包(成功终态)
--   ROLLBACK_REQUESTED:  加载失败/超时,回滚进行中(中间态)
--   FAILED:              回滚完成,已恢复上一稳定包(失败终态)
CREATE TABLE deployment_job (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    map_session_id UUID NOT NULL REFERENCES map_session (id),
    status TEXT NOT NULL,
    previous_stable_package_id UUID REFERENCES map_package (id),
    current_stable_package_id UUID REFERENCES map_package (id),
    result TEXT,
    receipt_payload TEXT,
    triggered_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_deployment_job_map_package UNIQUE (map_package_id),
    CONSTRAINT chk_deployment_job_stable_packages CHECK (
        (status = 'DELIVERED' AND current_stable_package_id = map_package_id)
        OR (status IN ('CREATED','DEPLOYING','ROLLBACK_REQUESTED') AND current_stable_package_id IS NULL)
        OR (status = 'FAILED' AND (current_stable_package_id = previous_stable_package_id
                                   OR (previous_stable_package_id IS NULL AND current_stable_package_id IS NULL)))
    )
);

CREATE INDEX idx_deployment_job_status_triggered ON deployment_job (status, triggered_at)
    WHERE status = 'DEPLOYING';
```

- [ ] **Step 4: 编写迁移测试(RED)**

在 `FlywayMigrationTest.java` 新增:

```java
@Test
void deploymentJobTableExistsAfterMigration() {
    // 复用既有 expectedTablesExistAfterMigration 机制,断言 deployment_job 在迁移后存在
    assertThat(tablesAfterMigration()).contains("deployment_job");
}

@Test
void deploymentJobCheckConstraintRejectsInvalidRows() {
    // 复用 M3-A mapApprovalCheckConstraintRejectsInvalidRows 的 createValidMapPackageRow() 辅助
    // 建 map_package 行后,插入 status=DELIVERED 但 current_stable_package_id 为 NULL → 违反 CHECK
    UUID pkgId = createValidMapPackageRow();
    UUID jobId = UUID.randomUUID();
    UUID sessionId = UUID.randomUUID();
    // 先建一个合法 session 行(createValidMapPackageRow 内部已建,或单独建)
    jdbcTemplate.update("INSERT INTO deployment_job (id, map_package_id, map_session_id, status) VALUES (?,?,?,?)",
            jobId, pkgId, sessionId, "DELIVERED");  // 缺 current_stable_package_id = 候选
    // 期望抛 DataIntegrityViolationException(用 hasCauseInstanceOf 模式,见 M3-A Task 4)
}
```

先跑确认失败(表/约束未生效)。注意:测试中插入 deployment_job 需先有合法 map_package + map_session 行(用既有 fixture 辅助建链)。

- [ ] **Step 5: 跑测试确认绿**

运行 `cd services/studio-api && mvn test -Dtest=FlywayMigrationTest` → 预期 PASS。

- [ ] **Step 6: 提交**

```bash
git add packages/contracts/openapi/studio-api.yaml services/studio-api/src/main/resources/db/migration/V7__deployment_module.sql services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
git commit -m "feat(contracts): M3-B 契约扩展(deployment DTO/路径/错误码)+ deployment_job 表(V7)"
```

---

## Task 2: 会话状态机补齐(三个新推进点 + FAILED 放宽)

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionStateMachineTest.java`

**Interfaces:**
- Consumes: M3-A 的 `advanceIfCurrentStatusIs(sessionId, from, to)` 辅助方法(SessionService:197)。
- Produces: `markDeploying(UUID)` / `markDelivered(UUID)` / `markFailed(UUID)`;`markReadyForApproval` 放宽接受 FAILED。

- [ ] **Step 1: 编写失败测试(RED)**

在 `SessionStateMachineTest.java` 新增(参照既有 markReadyForApproval 测试形状):

```java
@Test
void markDeploying_advancesFromApproved() {
    UUID sessionId = createSessionInStatus("APPROVED");
    sessionService.markDeploying(sessionId);
    assertThat(sessionStatus(sessionId)).isEqualTo("DEPLOYING");
}

@Test
void markDeploying_skipsWhenNotApproved() {
    UUID sessionId = createSessionInStatus("EDITING");
    sessionService.markDeploying(sessionId);
    assertThat(sessionStatus(sessionId)).isEqualTo("EDITING");  // 静默跳过
}

@Test
void markDelivered_advancesFromDeploying() {
    UUID sessionId = createSessionInStatus("DEPLOYING");
    sessionService.markDelivered(sessionId);
    assertThat(sessionStatus(sessionId)).isEqualTo("DELIVERED");
}

@Test
void markFailed_advancesFromDeploying() {
    UUID sessionId = createSessionInStatus("DEPLOYING");
    sessionService.markFailed(sessionId);
    assertThat(sessionStatus(sessionId)).isEqualTo("FAILED");
}

@Test
void markReadyForApproval_alsoAcceptsFailed() {
    // D-FSM-7:发布失败后可重新走校验/构建/审批
    UUID sessionId = createSessionInStatus("FAILED");
    sessionService.markReadyForApproval(sessionId);
    assertThat(sessionStatus(sessionId)).isEqualTo("READY_FOR_APPROVAL");
}
```

跑确认失败(方法不存在)。

- [ ] **Step 2: 实现推进方法(GREEN)**

在 `SessionService.java` 的 `markApproved` 方法后新增:

```java
/** APPROVED → DEPLOYING(trigger release-agent 成功后由 DeploymentService 调用)。 */
public void markDeploying(UUID sessionId) {
    advanceIfCurrentStatusIs(sessionId, SessionStatus.APPROVED, SessionStatus.DEPLOYING);
}

/** DEPLOYING → DELIVERED(收到 SUCCESS 回执)。 */
public void markDelivered(UUID sessionId) {
    advanceIfCurrentStatusIs(sessionId, SessionStatus.DEPLOYING, SessionStatus.DELIVERED);
}

/** DEPLOYING → FAILED(收到失败回执或超时判定;ROLLBACK_REQUESTED 在会话侧不单独持久化)。 */
public void markFailed(UUID sessionId) {
    advanceIfCurrentStatusIs(sessionId, SessionStatus.DEPLOYING, SessionStatus.FAILED);
}
```

修改 `markReadyForApproval` 放宽接受 FAILED(参照 M3-A 放宽 markEditingStarted 接受 READY_FOR_APPROVAL 的模式):

```java
public void markReadyForApproval(UUID sessionId) {
    // D-FSM-7:发布 FAILED 后可重新校验/构建/审批,走新流程
    advanceIfCurrentStatusIs(sessionId, SessionStatus.VALIDATING, SessionStatus.READY_FOR_APPROVAL);
}
```

注意:`advanceIfCurrentStatusIs` 只接受单一 from。需改为支持多 from(像 markEditingStarted 那样),或新增重载。最简方案:把 markReadyForApproval 改成显式判断(不用 advanceIfCurrentStatusIs):

```java
public void markReadyForApproval(UUID sessionId) {
    MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
    String current = entity.getStatus();
    if (SessionStatus.VALIDATING.getValue().equals(current)
            || SessionStatus.FAILED.getValue().equals(current)) {
        entity.setStatus(SessionStatus.READY_FOR_APPROVAL.getValue());
        sessionRepository.save(entity);
    }
}
```

- [ ] **Step 3: 跑测试确认绿**

运行 `mvn test -Dtest=SessionStateMachineTest` → 预期 PASS。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionStateMachineTest.java
git commit -m "feat(session): 补齐 M3-B 发布状态机三推进点 + FAILED 放宽(D-FSM-5/6/7)"
```

---

## Task 3: PackageService 写入 autowareCompatibility

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java`

**Interfaces:**
- Consumes: M3-A 的 `buildManifest` 方法(ApprovalService 调用,或 PackageService 内部)。
- Produces: manifest 的 `autowareCompatibility` 字段被填充。

**背景**:autowareCompatibility 在 release-agent 验签范围内,必须在签名前由 manifest 构建方(PackageService 或 ApprovalService.buildManifest)写入。M3-A 的 buildManifest 在 ApprovalService 内,需定位它。

- [ ] **Step 1: 定位 buildManifest**

读 `ApprovalService.buildManifest`,找到 manifest 构建处。确认 `setRobotModel` 调用位置,在其后新增 `setAutowareCompatibility`。

- [ ] **Step 2: 写入占位值**

在 buildManifest 中,`manifest.setRobotModel(...)` 后新增:

```java
// M3-B:autowareCompatibility 占位值(M3-B 无真实 Autoware 版本检测)
// 在签名范围内,release-agent 验签后据此校验目标兼容性
manifest.setAutowareCompatibility("autoware.universe 1.0-mvp");
```

- [ ] **Step 3: 跑既有测试确认无回归**

运行 `mvn test -Dtest=ApprovalServiceTest,ApprovalApiIntegrationTest` → 预期 PASS(autowareCompatibility 非空不影响既有断言)。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalService.java
git commit -m "feat(approval): manifest 写入 autowareCompatibility 占位值(M3-B,schemaVersion 1.1)"
```

---

## Task 4: DeploymentJobEntity + Repository

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentJobEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentJobRepository.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentJobRepositoryTest.java`

**Interfaces:**
- Consumes: V7 的 `deployment_job` 表。
- Produces: `DeploymentJobEntity`(Persistable<UUID> + @PersistenceCreator)、`DeploymentJobRepository`(`findByMapPackageId`、`findDeployingJobsForTimeoutScan`)。

- [ ] **Step 1: 编写 DeploymentJobEntity**

参照 `ApprovalEntity.java` / `MapPackageEntity.java` 的 Persistable + @PersistenceCreator 模式:

```java
package com.hdmapstudio.studioapi.deployment;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * 发布工单实体(M3-B)。Persistable + isNew 语义照抄 ApprovalEntity/MapPackageEntity:
 * 查出的实体 isNew=false → UPDATE;新建实体 isNew=true → INSERT。
 */
@Table("deployment_job")
public class DeploymentJobEntity implements Persistable<UUID> {

    @Id @Column("id") private UUID id;
    @Column("map_package_id") private UUID mapPackageId;
    @Column("map_session_id") private UUID mapSessionId;
    private String status;
    @Column("previous_stable_package_id") private UUID previousStablePackageId;
    @Column("current_stable_package_id") private UUID currentStablePackageId;
    private String result;
    @Column("receipt_payload") private String receiptPayload;
    @Column("triggered_at") private Instant triggeredAt;
    @Column("completed_at") private Instant completedAt;
    @Column("created_at") private Instant createdAt;

    @Transient private final boolean isNew;

    public DeploymentJobEntity() { this.isNew = true; }

    @PersistenceCreator
    public DeploymentJobEntity(/* 全字段,isNew=false */ ..., boolean isNew) {
        // 赋值所有字段,this.isNew = isNew;
    }

    @Override public UUID getId() { return id; }
    @Override public boolean isNew() { return isNew; }
    // ... 所有 getter/setter
}
```

(实施者须先完整读 ApprovalEntity.java,镜像其字段/构造/getter/setter 结构,不要凭空写。)

- [ ] **Step 2: 编写 DeploymentJobRepository**

```java
package com.hdmapstudio.studioapi.deployment;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface DeploymentJobRepository extends CrudRepository<DeploymentJobEntity, UUID> {

    /** 按候选包查工单(幂等建单用)。 */
    Optional<DeploymentJobEntity> findByMapPackageId(UUID mapPackageId);

    /** 超时扫描:DEPLOYING 且 triggered_at 早于阈值的工单。 */
    @org.springframework.data.jdbc.repository.query.Query("""
            SELECT * FROM deployment_job
            WHERE status = 'DEPLOYING' AND triggered_at < :threshold
            """)
    List<DeploymentJobEntity> findDeployingJobsOlderThan(
            @org.springframework.data.repository.query.Param("threshold") Instant threshold);
}
```

- [ ] **Step 3: 编写 Repository 测试(RED→GREEN)**

参照 `ApprovalRepositoryTest.java`(M3-A Task 4)的装配(@JdbcTest + Testcontainers)。测试:

```java
@Test
void save_insertsNewEntity_andFindByMapPackageIdReturnsIt() { ... }

@Test
void checkConstraintRejectsDeliveredWithoutCurrentStablePackage() {
    // 验证 CHECK 约束:DELIVERED 态 current 必须等于 map_package_id
}

@Test
void findDeployingJobsOlderThan_returnsOnlyStaleDeployingJobs() { ... }
```

- [ ] **Step 4: 跑测试确认绿**

运行 `mvn test -Dtest=DeploymentJobRepositoryTest` → 预期 PASS。

- [ ] **Step 5: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/ services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentJobRepositoryTest.java
git commit -m "feat(deployment): DeploymentJobEntity + Repository(M3-B Task 4)"
```

---

## Task 5: ReleaseAgentClient(HTTP 调 release-agent)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/ReleaseAgentClient.java`

**Interfaces:**
- Produces: `ReleaseAgentClient.triggerDeploy(DeploymentTriggerRequest)` —— HTTP POST 到 release-agent 的 `/deploy`。
- 模式参照 `MapWorkerClient`(M2,MockBean 注入,测试时桩)。

- [ ] **Step 1: 定义触发请求记录**

```java
package com.hdmapstudio.studioapi.deployment;

import java.util.UUID;
import java.util.Map;

/** 触发 release-agent 执行发布的请求(studio-api → release-agent)。 */
public record DeploymentTriggerRequest(
        UUID deploymentJobId,
        UUID mapPackageId,
        UUID previousStablePackageId,  // 可空(首次发布)
        String manifestJson,           // map_approval 生效行的 manifest_json 原文
        String signature,              // map_approval 生效行的 signature
        String signingKeyId            // map_approval 生效行的 signing_key_id
) {}
```

- [ ] **Step 2: 实现 ReleaseAgentClient**

```java
package com.hdmapstudio.studioapi.deployment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** HTTP 调 release-agent(参照 MapWorkerClient 形状,可被 MockBean 替换)。 */
@Component
public class ReleaseAgentClient {

    private final RestClient restClient;

    public ReleaseAgentClient(@Value("${hdmap.release-agent.url:http://release-agent:8081}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public void triggerDeploy(DeploymentTriggerRequest request) {
        restClient.post().uri("/deploy").body(request).retrieve().toBodilessEntity();
    }
}
```

- [ ] **Step 3: 跑编译确认**

运行 `mvn -f services/studio-api/pom.xml compile -q` 确认无报错。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/ReleaseAgentClient.java
git commit -m "feat(deployment): ReleaseAgentClient HTTP 客户端(M3-B Task 5)"
```

---

## Task 6: DeploymentService(状态机主:建单/trigger/回执/超时)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentService.java`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentServiceTest.java`

**Interfaces:**
- Consumes: Task 2 的 `SessionService.markDeploying/markDelivered/markFailed`、Task 4 的 `DeploymentJobRepository`、Task 5 的 `ReleaseAgentClient`、M3-A 的 `MapPackageRepository`/`ApprovalRepository`/`RevisionService`。
- Produces: `createJob(UUID mapPackageId, String actorSubject)`、`getJob(UUID jobId)`、`processReceipt(UUID jobId, DeploymentResult result, String payload)`、`scanTimeouts()`。

- [ ] **Step 1: 编写单元测试(RED)**

参照 `ApprovalServiceTest.java`(M3-A Task 6,@Mock + 手动 new + 共享 stub helper)。覆盖:

```java
@Test
void createJob_rejectsWhenPackageNotReady() { /* status != READY → DEPLOYMENT_NOT_ALLOWED */ }
@Test
void createJob_rejectsWhenNoApprovedDecision() { /* map_approval 无生效行 → DEPLOYMENT_NOT_ALLOWED */ }
@Test
void createJob_rejectsWhenSessionNotApproved() { /* 会话非 APPROVED → DEPLOYMENT_NOT_ALLOWED */ }
@Test
void createJob_createsAndTriggersAndAdvancesSession() { /* 四道门禁全过 → CREATED→DEPLOYING + 会话 DEPLOYING */ }
@Test
void createJob_returnsExistingWhenDuplicateMapPackage() { /* 幂等:撞唯一索引 → 重查返回 */ }
@Test
void processReceipt_successAdvancesToDelivered() { /* SUCCESS → DELIVERED + current=候选 + 会话 DELIVERED */ }
@Test
void processReceipt_failureAdvancesToFailed() { /* LOAD_FAILED/TIMEOUT → FAILED + current=previous + 会话 FAILED */ }
@Test
void processReceipt_idempotentWhenAlreadyFinalized() { /* 已 DELIVERED/FAILED → 幂等返回 */ }
@Test
void scanTimeouts_marksStaleDeployingAsFailed() { /* DEPLOYING 超 60s → FAILED */ }
```

stub helper 照抄 ApprovalServiceTest 的 `stubContext` 思路:四层 stub(package/approval/session/revision),不互相覆盖。

- [ ] **Step 2: 实现 DeploymentService(GREEN)**

核心方法:

```java
@Transactional
public DeploymentJob createJob(UUID mapPackageId, String actorSubject) {
    // 1. 查包 → status 必须 READY,否则 DEPLOYMENT_NOT_ALLOWED
    // 2. 查 approval 生效行 → 必须存在,否则 DEPLOYMENT_NOT_ALLOWED
    // 3. 查会话 → 必须 APPROVED,否则 DEPLOYMENT_NOT_ALLOWED
    // 4. 固化 previousStablePackageId(查最近 DELIVERED 工单的 current_stable_package_id)
    // 5. 插 deployment_job(CREATED);撞唯一索引 → catch DataIntegrityViolationException → 重查返回(幂等)
    // 6. trigger release-agent(ReleaseAgentClient.triggerDeploy),成功后:
    //    - 工单 CREATED→DEPLOYING + triggeredAt=now
    //    - 会话 markDeploying(D-FSM-5,同事务)
    // 7. 返回 DeploymentJob DTO
}

@Transactional
public void processReceipt(UUID jobId, DeploymentResult result, String payload) {
    // FOR UPDATE 锁工单行
    // 幂等:已 DELIVERED/FAILED → 直接返回(DEPLOYMENT_ALREADY_FINALIZED 不抛,静默幂等)
    // SUCCESS → DELIVERED + current=mapPackageId + 会话 markDelivered
    // LOAD_FAILED/TIMEOUT → FAILED + current=previous + 会话 markFailed
    // completedAt=now, receiptPayload=payload(序列化)
}

@Transactional
public void scanTimeouts() {
    // 查 findDeployingJobsOlderThan(now - 60s)
    // 每条 → 同 processReceipt 的 FAILED 分支逻辑(result=TIMEOUT)
}
```

- [ ] **Step 3: 跑测试确认绿**

运行 `mvn test -Dtest=DeploymentServiceTest` → 预期 PASS。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentService.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentServiceTest.java
git commit -m "feat(deployment): DeploymentService 状态机主(建单/trigger/回执/超时)(M3-B Task 6)"
```

---

## Task 7: DeploymentController + DeploymentScheduler

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentController.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentScheduler.java`

**Interfaces:**
- Consumes: Task 6 的 `DeploymentService`。
- Produces: 3 个 HTTP 端点 + @Scheduled 超时扫描。

- [ ] **Step 1: 实现 DeploymentController**

参照 `ApprovalController.java`(M3-A Task 7,@AuthenticationPrincipal String subject 模式):

```java
@RestController
@RequestMapping("/api/v1")
public class DeploymentController {

    private final DeploymentService deploymentService;

    @PostMapping("/deployment-jobs")
    @PreAuthorize("hasRole('DEPLOYMENT_MANAGER')")
    public DeploymentJob createDeploymentJob(@RequestBody CreateDeploymentJobRequest req,
                                             @AuthenticationPrincipal String subject) {
        return deploymentService.createJob(req.getMapPackageId(), subject);
    }

    @GetMapping("/deployment-jobs/{id}")
    @PreAuthorize("hasAnyRole('DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public DeploymentJob getDeploymentJob(@PathVariable UUID id) {
        return deploymentService.getJob(id);
    }

    @PostMapping("/gateway/deployment-receipts")
    @PreAuthorize("hasRole('ROBOT_GATEWAY')")
    public DeploymentJob reportReceipt(@RequestBody DeploymentReceiptRequest req) {
        deploymentService.processReceipt(req.getDeploymentJobId(), req.getResult(),
                req.getPayload() == null ? null : objectMapper.writeValueAsString(req.getPayload()));
        return deploymentService.getJob(req.getDeploymentJobId());
    }
}
```

- [ ] **Step 2: 实现 DeploymentScheduler**

```java
@Component
public class DeploymentScheduler {
    private final DeploymentService deploymentService;

    @Scheduled(fixedDelayString = "${hdmap.deployment.timeout-scan-ms:30000}")
    public void scanTimeouts() {
        deploymentService.scanTimeouts();
    }
}
```

在 `StudioApiApplication` 加 `@EnableScheduling`(若未启用)。

- [ ] **Step 3: 跑编译确认**

运行 `mvn -f services/studio-api/pom.xml compile -q`。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentController.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/deployment/DeploymentScheduler.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/StudioApiApplication.java
git commit -m "feat(deployment): DeploymentController + 超时扫描调度器(M3-B Task 7)"
```

---

## Task 8: studio-api 端到端集成测试

**Files:**
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentApiIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1-7 的全部。走完整链路:SessionFixtures → lock → validate → build → approve → createDeploymentJob(ReleaseAgentClient 用 MockBean 桩返回不同结果)。

- [ ] **Step 1: 编写集成测试**

参照 `ApprovalApiIntegrationTest.java`(M3-A Task 7)的装配(@SpringBootTest @AutoConfigureMockMvc @ContextConfiguration PostgresTestContainerConfig + @MockBean MapWorkerClient)。新增 `@MockBean ReleaseAgentClient` 与 `@MockBean ManifestService`。

链路:`buildPackage()`(复用 ApprovalApiIntegrationTest 的建包辅助)→ approve → createDeploymentJob。

```java
@Test
void deploymentManagerDeploysAndGetsDelivered() throws Exception {
    // 建包 → 审批 → 建单 → 桩 release-agent 回调 SUCCESS → 工单 DELIVERED + 会话 DELIVERED
}

@Test
void loadFailureTriggersAutomaticRollback() throws Exception {
    // 蓝图验收剧本:桩回执 LOAD_FAILED → 工单 FAILED + current 指回 previous + 会话 FAILED + 回执原文落库
}

@Test
void timeoutJobIsMarkedFailed() throws Exception {
    // 建单 → 不回调 → 手动调 scanTimeouts(或改 triggeredAt 为过去) → FAILED
}

@Test
void mapEditorCannotCreateDeploymentJob() throws Exception { /* 403 */ }

@Test
void robotGatewayCanReportReceipt() throws Exception { /* ROBOT_GATEWAY 角色可调回执端点 */ }

@Test
void unauthenticatedRejected() throws Exception { /* 401 */ }

@Test
void duplicateReceiptIsIdempotent() throws Exception { /* 重复回执幂等 */ }

@Test
void cannotDeployWithoutApprovedDecision() throws Exception { /* 无 APPROVED 决议 → 409 */ }
```

- [ ] **Step 2: 跑测试确认绿**

运行 `mvn test -Dtest=DeploymentApiIntegrationTest` → 预期 PASS。

- [ ] **Step 3: 提交**

```bash
git add services/studio-api/src/test/java/com/hdmapstudio/studioapi/deployment/DeploymentApiIntegrationTest.java
git commit -m "test(deployment): studio-api 端到端集成测试(M3-B Task 8)"
```

---

## Task 9: release-agent 服务(验签+安装+网关+回传)

**Files:**
- Create: `services/release-agent/`(完整模块)

**Interfaces:**
- Consumes: studio-api 的 `DeploymentTriggerRequest`(复用 contracts DTO)、M3-A 公钥配置 `hdmap.signing.public-key`。
- Produces: 独立可启动的 Spring Boot 服务,POST /deploy 端点,FakeGatewayAdapter。

- [ ] **Step 1: 创建 release-agent 模块骨架**

创建 `services/release-agent/pom.xml`(继承 spring-boot-starter-parent,Java 21,依赖 spring-boot-starter-web + 复用 contracts 生成的 DTO——需把 studio-api 的 openapi-generator 配置提取共享或在本模块重新配置生成)。

**注意**:contracts 生成目前内联在 studio-api 的 pom.xml。release-agent 要复用生成的 DTO,有两种方案:
- 方案 A(推荐):release-agent 的 pom.xml 也配 openapi-generator-maven-plugin(复制 studio-api 的配置片段),生成同名包 `com.hdmapstudio.studioapi.contracts`。DTO 同名,DeploymentTriggerRequest 可复用。
- 方案 B:release-agent 自定义一个本地 record(不入 contracts)。但破坏"合约先行"。

实施者选方案 A:复制 studio-api pom.xml 中 `<build>` 下的 build-helper + openapi-generator 配置到 release-agent pom.xml,生成相同 DTO 包。

- [ ] **Step 2: 实现 ManifestVerifier(验签)**

搬 studio-api `ManifestSigner.verify` 的逻辑:

```java
@Component
public class ManifestVerifier {
    private final PublicKey publicKey;  // 从 hdmap.signing.public-key 加载(X.509 base64)

    public boolean verify(String manifestJson, String signatureBase64) {
        // Ed25519 verify:直接对 manifestJson UTF-8 字节验签,不重新序列化
        Signature sig = Signature.getInstance("Ed25519");
        sig.initVerify(publicKey);
        sig.update(manifestJson.getBytes(StandardCharsets.UTF_8));
        return sig.verify(Base64.getDecoder().decode(signatureBase64));
    }
}
```

- [ ] **Step 3: 实现 PackageInstaller(路径级原子安装+回滚)**

```java
@Component
public class PackageInstaller {
    // 写候选包到 /var/maps/<jobId>.osm
    // 原子更新软链 /var/maps/current.osm → 新路径(用 Files.move + StandardCopyOption.ATOMIC_MOVE)
    // rollback():软链指回 previousStable 路径
}
```

- [ ] **Step 4: 实现 RobotGatewayAdapter 接口 + FakeGatewayAdapter**

```java
public interface RobotGatewayAdapter {
    LoadResult load(UUID mapPackageId);
    // TODO M3-B+: 接入真实 ROS 1 / Autoware 加载协议(蓝图:遇到未定义协议建适配器 + TODO)
    record LoadResult(Result result, Map<String, Object> payload) {}
    enum Result { OK, LOAD_FAILED, TIMEOUT }
}

@Component
@ConditionalOnProperty(name = "hdmap.gateway.adapter", havingValue = "fake", matchIfMissing = true)
public class FakeGatewayAdapter implements RobotGatewayAdapter {
    // 按配置或 deploymentJobId 注入预设结果(成功/加载失败/超时)
}
```

- [ ] **Step 5: 实现 DeployService(编排:验签→哈希校验→安装→调网关→回滚→回传)**

```java
@Service
public class DeployService {
    public void deploy(DeploymentTriggerRequest req) {
        // 1. 验签 manifestJson + signature(ManifestVerifier),失败 → 回执 LOAD_FAILED
        // 2. 哈希校验:拉取 osm_object_key 的文件,SHA256 == manifest.lanelet2Sha256,失败 → LOAD_FAILED
        // 3. 原子安装(PackageInstaller)
        // 4. 调网关(RobotGatewayAdapter.load)
        //    OK → 安装提交(候选成新稳定)
        //    LOAD_FAILED/TIMEOUT → 回滚(PackageInstaller.rollback)
        // 5. 回传回执(ReceiptReporter → studio-api POST /gateway/deployment-receipts)
    }
}
```

- [ ] **Step 6: 实现 DeployController + ReceiptReporter + Config**

- `DeployController`:`POST /deploy` 接收 DeploymentTriggerRequest,调 DeployService。
- `ReceiptReporter`:HTTP 调 studio-api `POST /api/v1/gateway/deployment-receipts`(带 ROBOT_GATEWAY 角色令牌——测试用 dev token 或配置)。
- `ReleaseAgentConfig`:加载公钥、studio-api URL。

- [ ] **Step 7: 编写 release-agent 单元测试**

```java
@Test
void verify_passesForValidSignature() { ... }
@Test
void verify_failsForTamperedSignature() { ... }
@Test
void deploy_succeedsAndReportsSuccess() { ... }
@Test
void deploy_rollsBackOnLoadFailure() { ... }
@Test
void deploy_rollsBackOnTimeout() { ... }
@Test
void deploy_rejectsWhenSignatureInvalid() { /* 不安装 */ }
```

- [ ] **Step 8: 跑 release-agent 测试**

运行 `cd services/release-agent && mvn test` → 预期 PASS。

- [ ] **Step 9: 提交**

```bash
git add services/release-agent/
git commit -m "feat(release-agent): 独立服务(验签+原子安装+网关适配器+回传)(M3-B Task 9)"
```

---

## Task 10: Docker Compose + 全量回归 + 文档收尾

**Files:**
- Modify: `infra/compose/docker-compose.yml`
- Modify: `docs/implementation-status.md`
- Modify: `README.md`

- [ ] **Step 1: Compose 新增 release-agent service**

在 `docker-compose.yml` 新增 release-agent 服务(独立容器,与 studio-api 同网络,引用 `hdmap.signing.public-key` 环境变量)。

- [ ] **Step 2: 跑全量测试**

```bash
cd services/studio-api && mvn test
cd ../release-agent && mvn test
```

预期:studio-api 全量绿(Task 1-8 新增测试 + 既有 199)、release-agent 绿。

- [ ] **Step 3: 更新 implementation-status.md**

追加 M3-B 章节:交付范围、退出条件逐条核对、哈希链贯通到交付端(release-agent 校验实际文件 SHA256)、M3-B 之后的 TODO(真实 ROS/Autoware 适配器)。

更新 M3 总览行为"✅ 完成(M3-A + M3-B)"。

- [ ] **Step 4: 更新 README**

补 release-agent 的启动方式与 Compose 说明。

- [ ] **Step 5: 提交**

```bash
git add infra/compose/docker-compose.yml docs/implementation-status.md README.md
git commit -m "docs: M3-B 实施状态收尾 + Compose release-agent 服务"
```

---

## 自审记录

**规格覆盖核对**(spec 各节 → 任务):

| spec 节 | 覆盖任务 |
|---|---|
| 3.1 deployment_job DDL | Task 1 Step 3 |
| 3.2 数据裁决(一包一工单/唯一回滚源/current 一致性) | Task 1(CHECK 测试)、Task 4(索引与 CHECK)、Task 6(改判/回滚实现) |
| 3.3 manifest schemaVersion 1.1 + autowareCompatibility | Task 1(契约字段)、Task 3(写入占位值) |
| 4.1-4.2 四个推进点 + D-FSM-5/6/7 | Task 2 |
| 5.1-5.3 三个端点 | Task 1(契约)、Task 7(Controller) |
| 5.4 三个 ErrorCode | Task 1 |
| 6.1-6.3 release-agent 职责与模块结构 | Task 9 |
| 6.3 FakeGatewayAdapter | Task 9 Step 4 |
| 7.1 错误三分法 | Task 6(门禁测试) |
| 7.2 并发(建单/回执/trigger 幂等) | Task 4(索引)、Task 6(Step 2 要点) |
| 7.3 超时兜底 | Task 6(scanTimeouts)、Task 7(Scheduler) |
| 8.1-8.2 studio-api 模块结构 | Task 4-7 |
| 9.1-9.4 测试矩阵 | Task 2/4/6/8/9 |
| 10 退出条件 | Task 10 Step 3 |
| 12 Compose | Task 10 Step 1 |

**类型一致性核对**:
- `DeploymentTriggerRequest(deploymentJobId, mapPackageId, previousStablePackageId, manifestJson, signature, signingKeyId)` 在 Task 5 定义、Task 6(createJob 构造它调 ReleaseAgentClient)、Task 9(release-agent DeployController 接收)消费。
- `DeploymentResult` 枚举在 Task 1 契约定义、Task 6(processReceipt 参数)、Task 9(回执)消费。
- `DeploymentJobStatus` 枚举在 Task 1 定义、Task 4(Entity status 字段)、Task 6(Service)消费。
- `SessionService.markDeploying/markDelivered/markFailed` 在 Task 2 定义、Task 6 消费。
- `DeploymentJobRepository.findByMapPackageId/findDeployingJobsOlderThan` 在 Task 4 定义、Task 6 消费。
