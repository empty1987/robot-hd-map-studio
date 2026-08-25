# M3-A:审批闭环(ApprovalModule)设计规格

**日期**:2026-08-24
**里程碑**:M3 第一片(共两片)
**前置**:M2 全部完成(M2-1~M2-6,master HEAD `bb0457d`)
**状态**:待审查

---

## 1. 范围与切片边界

### 1.1 M3 拆片

M3(APP 审批与机器人交付)拆成两片,本规格只覆盖 M3-A。

| 切片 | 范围 | 进程边界 |
|---|---|---|
| **M3-A(本规格)** | ApprovalModule、会话状态机补齐、Ed25519 包签名 | 纯 `studio-api` 进程内 |
| M3-B(后续规格) | `release-agent` 独立进程、GatewayModule 回执、自动回滚、Autoware 加载检查 | 跨进程 + 外部机器人网关协议 |

**拆片理由**:机器人网关协议当前拿不到真实接口定义。蓝图第 13.4 节要求"遇到未定义的机器人网关协议时,创建明确的接口适配器和 TODO,不要猜测协议"。把该风险隔离在 M3-B,M3-A 得以在完全确定的接口面上完整交付并测试。

### 1.2 M3-A 交付什么

APP(实施部署 APP)能够:读取候选包的质量摘要 → 批准或拒绝 → 批准时拿到一份 Ed25519 已签名的发布授权。

### 1.3 M3-A 明确不做

- `GET /deployment-jobs/{id}`、`POST /gateway/deployment-receipts` —— 属 M3-B
- `release-agent` 服务、原子安装、回滚 —— 属 M3-B
- Autoware 预加载校验(AW-5xx 规则层)—— 属 M3-B
- 签名验签方实现 —— M3-A 只产生签名,消费者在 M3-B

M3-A 交付后,存在一份"已签名但无人消费的发布授权",这是预期的切片边界,不是缺陷。

---

## 2. 现状与缺口

### 2.1 可复用的既有能力

| 能力 | 位置 | M3-A 如何使用 |
|---|---|---|
| `map_package` 表(READY/FAILED 二态) | V5 迁移 | 审批对象,**一列不改** |
| `PackageService.getByValidationRunId` | `mappackage/` | 新增 `getById` 平行方法 |
| `ValidationRun` + `ValidationSummary`(blockingCount/warningCount/byLayer) | `validation/` | 摘要数据来源 |
| 角色 `DEPLOYMENT_MANAGER`、`ROBOT_GATEWAY` | `SecurityConfig` + 契约 | 已定义,M3-A 首次实际使用 `DEPLOYMENT_MANAGER` |
| `map_session.status` CHECK 含全部 M3 状态 | V1 迁移 | 无需改 DDL,只需写入 |
| `SessionService.markEditingStarted` 幂等模式 | `session/SessionService.java:148` | 新状态推进方法照抄此形状 |
| `JwtTestSupport.tokenFor(jwtService, subject, roles...)` | `test/support/` | 造 `DEPLOYMENT_MANAGER` 令牌;`subject` 即 `decidedBy` 断言点 |

### 2.2 必须补齐的缺口

**缺口 1:会话状态机只推进到 `EDITING`。**

`SessionService.java:150` 是唯一写过 `map_session.status` 的业务代码(推进到 `EDITING`)。M2 的 validate/build 从未推进会话状态。`VALIDATING`/`READY_FOR_APPROVAL`/`APPROVED` 在 V1 的 CHECK 约束里定义了却无人写入。M3-A 补齐(见第 4 节)。

**缺口 2:包没有 packageId 直接寻址端点。**

M2-6 的包端点全部以 `validationRunId` 寻址。APP 拿到的是"包",不应被迫理解 `validationRun` 这个 Web 侧概念。M3-A 补 `GET /map-packages/{id}`(见第 5 节)。

**缺口 3:包无签名。**

蓝图冻结约束要求"最终交付格式是 Lanelet2 `.osm` + 已签名地图包清单",且"发布代理只信任服务端生成的已签名包"。M3-A 在审批时签名(见第 6 节)。

---

## 3. 数据模型

### 3.1 新表 `map_approval`(V6 迁移)

`map_package` 表**一列不动**——包是构建产物,构建完即不可变;审批是独立事实,存独立表。

```sql
-- map_approval:对候选包的审批决议(追加式日志)。
--
-- 追加式而非覆盖式:改判(拒绝后再批准)不删除历史行,而是把旧行置
-- superseded=true 并插入新行。审计能完整看到"先拒后批、谁改的判、
-- 拒绝理由是什么";同时改判无需重跑 validate/build。
--
-- 签名只在 APPROVED 时产生:蓝图 8.3 的清单语义是"发布授权",
-- 拒绝不产生授权,故 manifest_json/signature 为 NULL(CHECK 约束锁死)。
CREATE TABLE map_approval (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    decision TEXT NOT NULL,                       -- APPROVED | REJECTED
    decided_by TEXT NOT NULL,                     -- 决议人身份(JWT subject),与 map_session.created_by 同为 TEXT
    decided_at TIMESTAMPTZ NOT NULL,
    reason TEXT,                                  -- REJECTED 必填,APPROVED 必空
    manifest_json TEXT,                           -- 被签名的规范化 manifest 原文(UTF-8);REJECTED 时 NULL
    signature TEXT,                               -- Ed25519 base64(64 字节签名);REJECTED 时 NULL
    signing_key_id TEXT,                          -- 签名密钥标识,供轮换后定位验签公钥;REJECTED 时 NULL
    superseded BOOLEAN NOT NULL DEFAULT false,    -- 被后续决议取代
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_map_approval_decision CHECK (
        (decision = 'APPROVED'
             AND manifest_json IS NOT NULL AND signature IS NOT NULL
             AND signing_key_id IS NOT NULL AND reason IS NULL)
     OR (decision = 'REJECTED'
             AND manifest_json IS NULL AND signature IS NULL
             AND signing_key_id IS NULL AND reason IS NOT NULL)
    )
);

-- 并发安全核心:数据库保证任何时刻一个包最多一条生效决议。
-- 两个 DEPLOYMENT_MANAGER 同时审批时,后到者撞此索引失败(见 7.2 节处理)。
CREATE UNIQUE INDEX idx_map_approval_effective
    ON map_approval (map_package_id) WHERE superseded = false;

-- 历史查询与审计
CREATE INDEX idx_map_approval_package_history
    ON map_approval (map_package_id, decided_at DESC);
```

### 3.2 设计裁决

**D-DATA-1:追加式决议日志,不是一包一决议。**

早期方案是"一包最多一条决议、改判靠重新构建包"。该方案被否决:交付负责人误点拒绝后被迫重跑 validate + build,代价与错误严重程度不匹配。追加式日志保留审计不可变性(历史行内容永不修改,只改"哪条生效"),同时让改判成为一次普通写操作。

**D-DATA-2:部分唯一索引承担并发控制,不用应用层锁。**

`WHERE superseded = false` 让 PostgreSQL 原生保证生效决议唯一。这比 SELECT-then-INSERT 可靠(无竞态窗口),且审批是真实存在并发的场景——同一交付负责人可能在 APP 和 Web 后台各点一次。

**D-DATA-3:`signing_key_id` 现在就加,不等轮换时再加。**

M3-A 只有一把密钥,但该列若不在建表时加入,密钥轮换时就需要回填历史行。一列 TEXT 的成本远低于后续迁移。

**D-DATA-4:`decided_by` 存 JWT subject(TEXT),不建 user 表 FK。**

身份体系是外部 JWT,项目内无本地用户表。与既有 `map_session.created_by` 保持一致。

---

## 4. 会话状态机

### 4.1 四个推进点

| 迁移 | 触发时机 | 前置状态守卫 | 实现位置 |
|---|---|---|---|
| `EDITING → VALIDATING` | 提交校验,TX1 创建 `ValidationRun` 时 | `EDITING` | `ValidationService.startValidation` |
| `VALIDATING → EDITING` | 校验终态为 `BLOCKED`(有阻塞项,退回修复) | `VALIDATING` | `ValidationService.finalizeValidationRun` |
| `VALIDATING → READY_FOR_APPROVAL` | 包构建成功落 READY 后 | `VALIDATING` | `PackageService.build` |
| `READY_FOR_APPROVAL → APPROVED` | 审批决议为 APPROVED | `READY_FOR_APPROVAL` | `ApprovalService.decide` |

### 4.2 实现形状

全部照抄既有 `markEditingStarted` 的幂等 + 前置守卫模式:

```java
// SessionService 新增四个方法,同一形状
public void markValidating(UUID sessionId) {
    MapSessionEntity e = getSessionEntityOrThrow(sessionId);
    if (SessionStatus.EDITING.getValue().equals(e.getStatus())) {
        e.setStatus(SessionStatus.VALIDATING.getValue());
        sessionRepository.save(e);
    }
}
```

守卫使重复调用、乱序调用都安全,调用方不必保证只调一次。

### 4.3 设计裁决

**D-FSM-1:`READY_FOR_APPROVAL` 由 `PackageService` 推进,不由 `ValidationService` 推进。**

蓝图 8.1:"只有当 `ValidationRun` 中不存在阻塞项、Lanelet2 Builder 成功、包哈希和资产哈希链完整……时,APP 才能激活批准发布"。校验 PASSED 只是必要条件,包尚未构建时宣告"可审批"是假信号。故该迁移挂在 `PackageService.build` 落 READY 记录之后,与包写入同一事务。

包构建为 FAILED(LL2-4xx 业务失败)时**不推进**,会话留在 `VALIDATING`——无可交付的包,自然不可审批。

**D-FSM-2:`VALIDATING → EDITING` 回退是必需项,不是可选项。**

若不实现该回退,校验 BLOCKED 后会话永久停留 `VALIDATING`;而 `markValidating` 的前置守卫是 `EDITING`,下次提交校验将推不动,状态机自锁。

**D-FSM-3:审批拒绝**不**回退会话状态。**

`ApprovalService.decide` 要求会话处于 `READY_FOR_APPROVAL` 才受理(蓝图:该状态才"允许交付负责人审批")。但 `REJECTED` 时会话**留在 `READY_FOR_APPROVAL`**。

理由:D-DATA-1 的改判路径要求"拒绝后能直接再批准同一个包"。若拒绝即把会话踢回 `EDITING`,改判时前置条件不满足,改判能力就废了。会话回到 `EDITING` 应由工程师**主动重新获取编辑锁**驱动——即由"人真的开始改了"触发,而非由"被拒了"触发。

**实现要求**:放宽既有 `markEditingStarted` 的前置守卫,除 `ASSET_INGESTED` 外也接受 `READY_FOR_APPROVAL`。

**D-FSM-4:跨模块写会话表的三条约束。**

`ValidationService`/`PackageService` 写 `map_session` 属跨模块写,受约束:

1. 只通过 `SessionService` 的具名方法写,不直接使用 `MapSessionRepository`——合法迁移集合只有 `SessionModule` 知道
2. 方法名描述**业务事件**(`markValidating`)而非状态赋值(`setStatus`),调用方无需知道目标状态
3. 状态推进与本模块写入同一事务——`PackageService.build` 已是 `@Transactional`;不得出现"包 READY 但会话仍在 VALIDATING"

`PackageService` 需新注入 `SessionService`,并经 `run.getRevisionId()` → `RevisionService` 查得 `sessionId`(`map_revision.session_id` 对 session 有 UNIQUE 约束,单草稿模型下可唯一定位)。这是 M3-A 对 M2 代码的唯一侵入。

`ValidationService` 已注入 `SessionService` 与 `RevisionService`,无需新依赖。

---

## 5. API 契约

三个新端点,全部加入 `packages/contracts/openapi/studio-api.yaml`(合约先行,前后端类型由此生成,禁止手写重复类型)。

### 5.1 `GET /map-packages/{mapPackageId}`

```yaml
security:
  - bearerAuth: [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
responses:
  200: MapPackage
  401/403/404: 标准响应
```

M2-6 的 `/validation-runs/{id}/package` 保留(Web 用)。两套寻址共享同一 `PackageService`,新增 `getById(UUID)` 方法,不复制逻辑。

### 5.2 `GET /map-packages/{mapPackageId}/approval-summary`

```yaml
security:
  - bearerAuth: [DEPLOYMENT_MANAGER, SYSTEM_WORKER]   # 不含 MAP_EDITOR / MAP_REVIEWER
responses:
  200: ApprovalSummary
```

```yaml
ApprovalSummary:
  type: object
  required: [mapPackageId, packageStatus, validationStatus, ruleSetVersion,
             blockingCount, warningCount, byLayer, hashChain, approvable]
  properties:
    mapPackageId:     {type: string, format: uuid}
    packageStatus:    {type: string, enum: [READY, FAILED]}
    validationStatus: {type: string, enum: [RUNNING, PASSED, BLOCKED, FAILED]}
    ruleSetVersion:   {type: string}
    blockingCount:    {type: integer, format: int32}
    warningCount:     {type: integer, format: int32}
    byLayer:                                    # 复用 ValidationSummary 结构
      type: object
      additionalProperties: {type: integer, format: int32}
    hashChain:        {$ref: "#/components/schemas/PackageHashChain"}
    approvable:       {type: boolean}           # 服务端计算的门禁结论
    approvalBlockedReason: {type: string}       # approvable=false 时的原因
    currentDecision:  {$ref: "#/components/schemas/ApprovalDecision"}   # 无生效决议时省略

PackageHashChain:
  type: object
  required: [revisionId, validationRunId, pointCloudSha256]
  properties:
    revisionId:       {type: string, format: uuid}
    validationRunId:  {type: string, format: uuid}
    pointCloudSha256: {type: string}
    lanelet2Sha256:   {type: string}            # 包 FAILED 时省略
```

**D-API-1:摘要不含逐条 issue。**

蓝图权限矩阵中 `DEPLOYMENT_MANAGER` 的"查看质量详情"能力值为"摘要"。逐条 issue 的 `message`/`anchorGeometry` 是 Web 三维定位修复用的,APP 无三维视图可定位。`byLayer` 聚合计数足以回答"问题出在哪一层"。

**D-API-2:摘要不对 `MAP_EDITOR`/`MAP_REVIEWER` 开放。**

这是审批决策面板,非编辑辅助信息。Web 侧若需展示"包已批准"状态,走 `GET /map-packages/{id}`(对读角色开放)即可。

**D-API-3:`approvable` 由服务端计算。**

守住蓝图冻结约束"所有阻塞性质量结论只能由服务端生成"。该字段让 UI 能提前灰掉按钮并给出理由,但**不是安全边界**——APP 即便无视它强行提交审批,服务端仍按 5.3 的四道门禁独立判定。二者共享同一私有判定方法,保证结论一致。

### 5.3 `POST /map-packages/{mapPackageId}/approval`

```yaml
security:
  - bearerAuth: [DEPLOYMENT_MANAGER]          # 仅此一个角色
requestBody:
  ApprovalRequest:
    required: [decision]
    properties:
      decision: {type: string, enum: [APPROVED, REJECTED]}
      reason:   {type: string, maxLength: 1000}    # REJECTED 必填;APPROVED 时必须不传
responses:
  200: ApprovalDecision      # 新建、幂等命中、改判成功,均返回当前生效决议
  400: APPROVAL_REASON_REQUIRED
  409: APPROVAL_NOT_ALLOWED
  500: SIGNING_KEY_UNAVAILABLE
```

```yaml
ApprovalDecision:
  type: object
  required: [id, mapPackageId, decision, decidedBy, decidedAt]
  properties:
    id:            {type: string, format: uuid}
    mapPackageId:  {type: string, format: uuid}
    decision:      {type: string, enum: [APPROVED, REJECTED]}
    decidedBy:     {type: string}
    decidedAt:     {type: string, format: date-time}
    reason:        {type: string}                        # REJECTED 时存在
    manifest:      {$ref: "#/components/schemas/MapPackageManifest"}  # APPROVED 时存在
    signature:     {type: string}                        # APPROVED 时存在,base64
    signingKeyId:  {type: string}                        # APPROVED 时存在
```

**服务端受理审批的四道门禁**(任一不过即 409,不落库):

1. 包存在且 `status = READY`
2. 关联 `ValidationRun.status = PASSED`
3. 会话状态 = `READY_FOR_APPROVAL`
4. 哈希链完整:`pointCloudSha256` 与 `lanelet2Sha256` 均非空

门禁 4 表面冗余(READY 包必有二者),但它是哈希链不变量的显式断言——蓝图核心不变量第 1 条:"任何一环缺失都应视为错误"。在签名前最后一刻再验一次链完整性。

**幂等与改判的区分**(不需要客户端传幂等键):

| 提交内容 | 生效决议状态 | 行为 |
|---|---|---|
| `decision` 与生效决议**相同** | 存在 | 直接返回既有行,不新增、不重新签名 |
| `decision` 与生效决议**不同** | 存在 | 改判:置旧行 `superseded=true`,插入新行 |
| 任意 | 不存在 | 新建决议 |

### 5.4 新增 ErrorCode

追加到契约 `ErrorCode` 枚举(位置在 `INTERNAL_ERROR` 之前,与既有约定一致):

| 码 | HTTP | 语义 |
|---|---|---|
| `APPROVAL_NOT_ALLOWED` | 409 | 四道门禁任一未过 |
| `APPROVAL_REASON_REQUIRED` | 400 | `REJECTED` 未提供 reason |
| `SIGNING_KEY_UNAVAILABLE` | 500 | 签名私钥未配置或加载失败 |

`APPROVAL_NOT_ALLOWED` 用 409 而非 400:请求本身合法,是资源当前状态不允许该操作。

---

## 6. 签名机制

### 6.1 技术前提(已实测验证)

在本项目 JDK 21 上实测确认:

- `KeyPairGenerator.getInstance("Ed25519")` 原生可用,**零新依赖**
- 签名长度 64 字节;私钥 PKCS#8 base64 编码恰为 64 字符(适合环境变量注入)
- 篡改被签内容后验签返回 `false`
- Jackson `@JsonPropertyOrder` + record 产生**字节级确定**的序列化输出(同一输入两次序列化 `Arrays.equals` 为 true)

### 6.2 被签名的内容

```java
@JsonPropertyOrder({
    "schemaVersion", "mapPackageId", "projectId", "revisionId",
    "pointCloudSha256", "lanelet2Sha256", "coordinateReference",
    "robotModel", "validationRunId", "validationRuleSetVersion",
    "decidedBy", "decidedAt"
})
public record MapPackageManifest(
    String schemaVersion,                     // 恒 "1.0"
    UUID mapPackageId,
    UUID projectId,
    UUID revisionId,
    String pointCloudSha256,
    String lanelet2Sha256,
    CoordinateReference coordinateReference,  // {srid, origin: [x, y, z]}
    String robotModel,
    UUID validationRunId,
    String validationRuleSetVersion,
    String decidedBy,
    Instant decidedAt
) {}
```

**与蓝图 8.3 清单基线的两处有意偏差:**

| 偏差 | 理由 |
|---|---|
| 去掉 `autowareCompatibility` | M3-A 无 Autoware 预加载校验(AW-5xx 属 M3-B),现在填任何值都是虚构。M3-B 引入时作为**新字段追加在字段序末尾**,`schemaVersion` 升 `"1.1"`,旧签名仍可按旧序验证 |
| `approvedBy`/`approvedAt` 改名 `decidedBy`/`decidedAt` | 与表列名、`ApprovalDecision` 契约保持一致。清单只在 APPROVED 时生成,语义不丢失 |

**签名不包含 `signature` 字段自身**——manifest 是被签对象,签名是其产物,分开存储(表两列、契约两字段),避免自指。

**manifest 各字段的数据来源**(实施时按此取值,勿另行推断):

| 字段 | 来源 |
|---|---|
| `mapPackageId` / `revisionId` / `validationRunId` | `map_package` 行(`id` / `revision_id` / `validation_run_id`) |
| `pointCloudSha256` / `lanelet2Sha256` | `map_package` 行同名列(**不**从快照 JSON 自报值读取——沿用 M2-6 哈希链不变量) |
| `validationRuleSetVersion` | `map_package.rule_set_version` |
| `projectId` | `map_revision.session_id` → `map_session.project_id` |
| `robotModel` | `map_project.robot_model` |
| `coordinateReference` | `map_project` 的 `srid` / `origin_x` / `origin_y` / `origin_z`(会话坐标基准,哈希链第 2 环) |
| `decidedBy` | 当前请求 JWT 的 subject |
| `decidedAt` | 服务端 `Instant.now()`(**不**取客户端传值) |

`projectId` / `robotModel` / `coordinateReference` 需经 `map_revision` → `map_session` → `map_project` 两跳。`SessionService` 已注入 `MapProjectRepository`,故由它新增一个具名方法一次返回这三项:

```java
// SessionService 新增。ApprovalService 不直接访问 MapProjectRepository(遵守 D-FSM-4)。
public record SessionProjectContext(UUID projectId, String robotModel,
                                    int srid, double originX, double originY, double originZ) {}

public SessionProjectContext getProjectContext(UUID sessionId) { ... }
```

既有契约模型 `MapSession` 不含 `robotModel` 与项目坐标基准(二者在 `map_project` 表),故不能用 `getSessionOrThrow` 代替该方法。

### 6.3 签名与存储

```java
byte[] payload = objectMapper.writeValueAsBytes(manifest);   // 确定性字节
Signature s = Signature.getInstance("Ed25519");
s.initSign(privateKey);
s.update(payload);
String signature = Base64.getEncoder().encodeToString(s.sign());
```

`manifest_json` 列存**该 payload 的 UTF-8 字符串原文**,而非事后重新序列化的结果。M3-B 的 `release-agent` 验签时直接对 `manifest_json` 字节验证,无需自行重建 payload——既规避跨语言序列化差异,又保留 manifest 作为结构化数据的可解析性。

### 6.4 密钥管理

```yaml
# application.yml
hdmap:
  signing:
    private-key: ${HDMAP_SIGNING_PRIVATE_KEY:}    # PKCS#8 base64
    public-key:  ${HDMAP_SIGNING_PUBLIC_KEY:}     # X.509 base64,供 M3-B 分发
    key-id:      ${HDMAP_SIGNING_KEY_ID:dev}
```

| 约束 | 说明 |
|---|---|
| 私钥只从环境变量注入 | 绝不进代码库、绝不进日志、绝不出现在任何 API 响应 |
| 启动时校验但**不** fail-fast | `SigningKeyProvider` 在 `@PostConstruct` 尝试解析私钥;失败则记 WARN 并进入"签名不可用"状态,**应用仍正常启动**——M0~M2 功能不依赖签名,未配密钥的开发环境仍应能跑编辑与校验。审批请求到来时才返回 `SIGNING_KEY_UNAVAILABLE` |
| 测试用固定测试密钥对 | 置于 `src/test/resources/signing-test-key.properties`,与生产密钥隔离。测试密钥入库可接受——它只签测试数据 |
| `signing_key_id` 随决议落库 | 密钥轮换后,旧授权需知道用哪把公钥验签 |

### 6.5 签名失败的事务边界

```
门禁校验 → 组装 manifest → 签名 ──成功──→ 落 map_approval + 推进会话状态(同一事务)
                             │
                             └──失败──→ 抛 SIGNING_KEY_UNAVAILABLE,不落任何库
```

照搬 M2-6 裁决 R3:系统故障不产生业务记录。半条"已批准但未签名"的记录比没有记录更糟——它会让 M3-B 拿到一份无法验签的授权。

---

## 7. 错误处理与并发

### 7.1 错误分类

沿用 M2 已确立的三分法,不引入第四类:

| 类别 | 落库 | HTTP | 例子 |
|---|---|---|---|
| 业务拒绝 | 否 | 409 | 四道门禁任一未过 |
| 请求错误 | 否 | 400 | `REJECTED` 未给 reason |
| 系统故障 | 否 | 500 | 签名密钥不可用、数据库故障 |

**审批端点没有"业务失败但落库"的第四态**(区别于 `map_package` 的 READY/FAILED 二态)。原因:包的 FAILED 是 map-worker 给出的**业务结论**(LL2-4xx),有信息价值需留存;而审批门禁拒绝是**请求被挡下**,未产生任何决议,不该留记录。`decision = REJECTED` 是人主动作出的决议,与门禁拒绝是两回事。

### 7.2 并发审批处理

两个 `DEPLOYMENT_MANAGER` 同时审批同一包:

```
T1: UPDATE 旧行 superseded=true → INSERT 新行 → 提交 ✓
T2: UPDATE 旧行 superseded=true → INSERT 新行 → 撞 idx_map_approval_effective → DataIntegrityViolationException
```

`ApprovalService` 捕获该异常,**重新查询生效决议并返回**——转成幂等语义而非报错:

- 若重查到的决议与 T2 意图提交的相同(两人都点批准)→ 返回它即是正确答案
- 若不同(一人批一人拒)→ 返回先到者的决议;调用方从响应中可见"当前生效决议非我所提交",由 UI 提示

该处理比 M2-6 的 LOW-1(SELECT-then-INSERT 无锁,当时判定 MVP 场景不发生)更严格,因为审批确实存在并发场景:同一交付负责人可能在 APP 与 Web 后台各点一次。

---

## 8. 模块结构

```text
services/studio-api/src/main/java/com/hdmapstudio/studioapi/
  approval/                          # 新模块
    ApprovalController.java          # 三个端点的 REST 层
    ApprovalService.java             # 门禁判定、决议编排、改判、幂等
    ApprovalEntity.java              # map_approval 映射(Persistable<UUID> + @PersistenceCreator,照抄 MapPackageEntity)
    ApprovalRepository.java          # findEffectiveByPackageId / findHistoryByPackageId
    ManifestSigner.java              # 组装 manifest + Ed25519 签名
    SigningKeyProvider.java          # 密钥加载与可用性状态
  mappackage/
    PackageService.java              # 改:新增 getById;build 成功后推进会话状态
  session/
    SessionService.java              # 改:新增四个状态推进方法 + getProjectContext;放宽 markEditingStarted 守卫
  validation/
    ValidationService.java           # 改:推进 VALIDATING / BLOCKED 回退
```

**模块边界**:`ApprovalModule` 依赖 `PackageService`(读包)、`ValidationService`(读校验状态)、`SessionService`(读写会话状态),不反向被依赖。签名逻辑封装在 `ManifestSigner`,不泄漏到 Service 之外。

---

## 9. 测试矩阵

### 9.1 `ManifestSignerTest`(单元,不碰数据库)

| 用例 | 断言 |
|---|---|
| 同一 manifest 两次序列化 | 字节完全相同(确定性前提) |
| 签名后用公钥验签 | `true` |
| 篡改 manifest 任一字段后验签 | `false`(证明签名覆盖完整哈希链) |
| 私钥未配置时签名 | 抛 `SIGNING_KEY_UNAVAILABLE` |
| manifest 序列化字段序 | 与 `@JsonPropertyOrder` 声明序一致(防未来改动 record 字段序破坏历史签名) |

### 9.2 `ApprovalServiceTest`(Mockito,装配照抄 `PackageServiceTest`)

| 用例 | 断言 |
|---|---|
| 门禁全过 + APPROVED | 落库、签名非空、会话推进 `APPROVED` |
| 包 `status = FAILED` | 409 `APPROVAL_NOT_ALLOWED`,不落库 |
| `ValidationRun` 非 PASSED | 409,不落库 |
| 会话非 `READY_FOR_APPROVAL` | 409,不落库 |
| 哈希链缺失(`lanelet2Sha256` 为 null) | 409,不落库 |
| `REJECTED` 无 reason | 400 `APPROVAL_REASON_REQUIRED` |
| `REJECTED` | 落库、`manifest_json`/`signature` 为 null、会话**不**回退 |
| 重复提交同一决议 | 返回既有行,不新增、不重新签名 |
| 拒绝后改判批准 | 旧行 `superseded=true`、新行生效、无需重跑 build |
| 签名抛异常 | 不落库,异常传播 |

### 9.3 `ApprovalApiIntegrationTest`(真实 PostGIS,完整链路)

经 `SessionFixtures` → lock → features → validate → build → approve 全链路:

| 用例 | 断言 |
|---|---|
| `DEPLOYMENT_MANAGER` 批准 | 200;`decidedBy` == JWT subject;签名可用公钥验通过 |
| `MAP_EDITOR` 尝试审批 | 403(蓝图权限矩阵:仅 `DEPLOYMENT_MANAGER` 可批准发布) |
| `MAP_EDITOR` 读 `approval-summary` | 403(D-API-2) |
| 无令牌访问任一端点 | 401 |
| `approval-summary.approvable` | 与 POST 实际受理结果一致(共用同一判定方法) |
| 批准后 `GET /map-packages/{id}` | 可见;会话状态为 `APPROVED` |
| 哈希链贯通 | manifest 的 `pointCloudSha256` == 资产 sha256;`lanelet2Sha256` == 包的值 |

### 9.4 迁移与状态机测试

- `FlywayMigrationTest`:补 `map_approval` 表存在断言;补 CHECK 约束生效断言(插入违反约束的行应失败)
- `SessionServiceTest`:四个新状态推进方法的幂等性——非前置状态调用应静默跳过,不抛异常、不改状态

---

## 10. 退出条件

1. APP 能读质量摘要、批准/拒绝、批准时拿到 Ed25519 已签名授权
2. 会话状态机贯通 `EDITING → VALIDATING → READY_FOR_APPROVAL → APPROVED`,含 `VALIDATING → EDITING` 回退
3. 签名覆盖完整哈希链,篡改任一环验签失败(有测试证明)
4. 权限边界:仅 `DEPLOYMENT_MANAGER` 可审批;摘要不对编辑角色开放
5. 拒绝后可直接改判,无需重跑 validate/build
6. 全量测试绿

---

## 11. 对 M3-B 的交接面

M3-A 交付后,M3-B 可直接消费:

| 交接物 | 位置 | M3-B 如何使用 |
|---|---|---|
| 已签名授权 | `map_approval` 生效行(`manifest_json` + `signature` + `signing_key_id`) | `release-agent` 验签后据此安装 |
| 验签公钥 | `hdmap.signing.public-key` 配置 | 分发给 `release-agent` |
| 会话状态 `APPROVED` | `map_session.status` | `DEPLOYING` 迁移的前置状态 |
| manifest 的 `robotModel` / `coordinateReference` | manifest 字段 | 安装目标与坐标基准校验 |

M3-B 需新增(不在本规格范围):`deployment_job` 表、`GET /deployment-jobs/{id}`、`POST /gateway/deployment-receipts`、`RobotGatewayAdapter` 接口 + `FakeGatewayAdapter` 实现(可注入成功/加载失败/超时三种回执)、`autowareCompatibility` 字段与 `schemaVersion` "1.1"。
