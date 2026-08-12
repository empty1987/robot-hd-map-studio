# M1-1: 编辑协议地基(草稿/锁/幂等操作批次/ETag) 设计规格

## 目标

搭建 M1 全部编辑工具都要依赖的后端基础设施:`RevisionModule`。提供草稿(`MapRevision`)的创建、单人独占编辑锁(获取/心跳续期/过期/释放)、幂等操作批次提交、基于版本号的乐观并发冲突检测(ETag)、审计留痕。M1-1 完成后,`POST /map-revisions/{id}/operations` 应该能可靠地把任意"一坨 JSON"操作写入草稿并推进版本号,但完全不理解这些操作在语义上改变了什么——这是刻意的边界,语义(通道/区域/任务点/停靠点)留给 M1-2 的 `FeatureModule`。

## 架构

### 模块边界(关键决策)

`RevisionModule` 只管操作日志,不解释语义。它提供:

1. 锁的获取/续期/释放/过期查询
2. 幂等操作批次提交(校验锁 + 校验版本号 + 按 `operationId` 去重 + 原子写入 `edit_operation` 表 + 版本号 +1)
3. 草稿/版本号/锁状态的只读查询

`FeatureModule`(M1-2)不会修改 `RevisionModule` 的任何代码。它会:

- 拥有自己的 REST 端点接收具体的编辑请求(如"创建通道")
- 内部组装成 `RevisionModule` 认识的通用操作信封(`{operationId, type, payload}`),调用 `RevisionModule` 的批次提交服务方法完成锁/版本校验与日志写入
- 提交成功后,在同一个事务里把 `payload` 解析成具体的通道/区域记录,写入自己的表

两个模块通过 Java 方法调用直接组合(`FeatureModule` 依赖 `RevisionModule` 的 `RevisionService`),不是通过 HTTP 或消息队列。M1-1 完成时,`RevisionModule` 自带一个 `NOOP` 操作类型仅用于独立测试这条管道——`FeatureModule` 上线时不需要改动 `RevisionModule` 任何一行代码。

### 状态机衔接

M0 的 `SessionStatus` 已经预留了 `EDITING` 状态(M0 阶段只产出 `ASSET_INGESTED`)。M1-1 约定:首次成功获取锁时,如果该会话还没有 `MapRevision`,原子地创建一个并把 `MapSession.status` 从 `ASSET_INGESTED` 推进到 `EDITING`。MVP 阶段一个会话只有一个 `MapRevision`(不支持分支/多草稿并存)。

## 技术栈

延续 M0 基线:Spring Boot 3 / Java 21、PostgreSQL 16(Spring Data JDBC,非 JPA)、Flyway 迁移、JWT 鉴权(复用 M0-2 的 `JwtService`/`JwtAuthenticationFilter`)。

## 全局约束

1. 编辑锁令牌(`lockToken`)只在 API 请求/响应中传递,后端不做特殊处理要求前端不持久化——这是前端(M1-4)的责任,但 API 设计上 `lockToken` 必须能安全地作为一次性凭证使用(足够随机、有效期短)。
2. 操作批次必须整批原子提交:要么全部新操作都写入且版本号 +1,要么因为锁/版本冲突整批都不写入。不允许"批次内部分应用"的中间态。
3. `operationId` 幂等去重的粒度是单个操作,不是整批——批次内新旧操作混合时,只应用未见过的操作;如果整批操作全部已存在(纯网络重试场景),返回当前版本号,不产生新版本。
4. 版本号(`version`)是 `MapRevision` 上单调递增的 `bigint`,序列化为 HTTP 语义上的 ETag;冲突检测用简单的整数比较,不引入向量时钟或 CRDT。
5. 所有写操作(`lock`/`operations`)必须记录 `actor_subject`(取自 JWT)与时间戳,满足 CLAUDE.md 的审计要求。
6. 遵循"先扩展 contracts、再实现后端"的既有模式:本计划先在 `packages/contracts/openapi/studio-api.yaml` 新增 schema,再实现 Java 后端。

## 数据模型

```sql
-- V2__revision_module.sql (Flyway 迁移)

CREATE TABLE map_revision (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id UUID NOT NULL REFERENCES map_session(id),
    version BIGINT NOT NULL DEFAULT 0,
    lock_token UUID,
    lock_holder_subject TEXT,
    lock_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (session_id)  -- MVP:一个会话一个草稿
);

CREATE TABLE edit_operation (
    id UUID PRIMARY KEY,              -- 客户端生成的 operationId,幂等去重键
    revision_id UUID NOT NULL REFERENCES map_revision(id),
    sequence BIGINT NOT NULL,          -- 服务端赋值的批内顺序号
    type TEXT NOT NULL,                -- RevisionModule 不解析,原样存
    payload JSONB NOT NULL,            -- 同上
    actor_subject TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (revision_id, id)
);

CREATE INDEX idx_edit_operation_revision_sequence ON edit_operation(revision_id, sequence);
```

`FeatureModule`(M1-2)会在自己的迁移里新增通道/区域/任务点等表,不修改这两张表。

## 锁机制

- TTL 45 秒,前端每 15 秒心跳续期一次(3 次心跳的容错窗口)。
- `POST /api/v1/map-sessions/{sessionId}/revision/lock`:**入口按 `sessionId`(前端从会话 URL 已经拿到),不是 `revisionId`**——获取锁的第一次调用可能同时是"这个会话第一次进入编辑"的时刻,这时还没有 `MapRevision`,自然也没有 `revisionId` 可放进路径。
  - 该会话还没有 `MapRevision` → 原子创建一个(`version=0`)。
  - 无锁或锁已过期 → 创建新锁(新 `lockToken`)。
  - 锁被同一 `actor_subject` 持有且未过期 → 视为心跳续期,延长 `expiresAt`,`lockToken` 不变。
  - 锁被别的 `actor_subject` 持有且未过期 → `409 LOCK_CONFLICT`。
  - 响应:`{revisionId, lockToken, expiresAt, version}`——之后所有按 `revisionId` 寻址的端点(`operations`、`GET`、`DELETE .../lock`)都用这里返回的 `revisionId`。
- `DELETE /api/v1/map-revisions/{revisionId}/lock`:要求携带当前 `lockToken`,匹配则释放(清空 `lock_token`/`lock_holder_subject`/`lock_expires_at`);不匹配或已过期 → `409 LOCK_CONFLICT`(避免误释放别人刚获取的新锁)。
- 没有持有有效锁时,`POST .../operations` 一律拒绝——前端据此判断"当前是否只读"。

## 操作批次提交

`POST /api/v1/map-revisions/{revisionId}/operations`

请求头:`X-Lock-Token: {lockToken}`

请求体:
```json
{
  "expectedVersion": 3,
  "operations": [
    { "operationId": "uuid", "type": "string", "payload": {} }
  ]
}
```

处理流程(单个数据库事务):
1. 校验 `X-Lock-Token` 与当前 `lock_token` 匹配且未过期,否则 `409 LOCK_CONFLICT`。
2. 校验 `expectedVersion == 当前 version`,否则 `409 REVISION_CONFLICT`(响应体带上当前实际 `version`,供客户端 rebase)。
3. 按 `operationId` 过滤出批次中尚未记录过的操作;若全部已存在,直接返回当前 `version`(不 `+1`,视为纯重试)。
4. 未见过的操作按提交顺序分配 `sequence` 并写入 `edit_operation`;`version + 1`。
5. 返回新 `version` 与实际写入的操作数。

`GET /api/v1/map-revisions/{revisionId}` 返回草稿元信息(含当前 `version`、锁状态),供前端首次加载和冲突后刷新使用。

## Contracts 新增(先于后端实现)

`packages/contracts/openapi/studio-api.yaml` 新增:

- Schema:`MapRevision`(id/sessionId/version/lockHolderSubject?/lockExpiresAt?)、`AcquireLockResponse`(revisionId/lockToken/expiresAt/version)、`SubmitOperationsRequest`(expectedVersion/operations)、`EditOperationInput`(operationId/type/payload)、`SubmitOperationsResponse`(version/appliedCount)
- `ErrorCode` 新增:`LOCK_CONFLICT`、`REVISION_CONFLICT`
- 路径:`POST /map-sessions/{sessionId}/revision/lock`、`DELETE /map-revisions/{revisionId}/lock`、`POST /map-revisions/{revisionId}/operations`、`GET /map-revisions/{revisionId}`

## 测试计划

对应 CLAUDE.md `RevisionModule` 必须测试项(锁冲突、操作幂等、ETag 冲突):

- **锁**:空闲可获取;被占用时获取失败 409;同持有者心跳续期成功且 `lockToken` 不变;过期后新用户可获取;释放后立即可被他人获取;释放时 `lockToken` 不匹配返回 409。
- **操作幂等**:重复提交同一 `operationId` 不重复入库、不重复推进 `version`;新旧操作混合批次只应用新的且 `version` 只 `+1`(不按新增操作数累加);纯重试批次 `version` 完全不变。
- **版本冲突**:`expectedVersion` 与当前不符时整批拒绝,不产生任何 `edit_operation` 写入,`version` 不变。
- **无锁场景**:未持有锁或锁已过期时提交操作直接 409,不校验版本号(锁校验先于版本校验)。
- **会话状态衔接**:首次获取锁时,若该会话尚无 `MapRevision`,原子创建且 `MapSession.status` 从 `ASSET_INGESTED` 推进为 `EDITING`。

## 不在范围内(留到后续 M1 子计划)

- `type`/`payload` 的具体语义、任何几何/空间约束校验 —— M1-2(`FeatureModule`)
- 前端如何使用这套协议(锁获取时机、心跳定时器、5 秒节流打包、断网重放队列、冲突后的 rebase UI)—— M1-4
- 撤销/重做、属性检查器等编辑体验 —— M1-5

## M1-1 完成后交给 M1-2/M1-4 的契约

- `RevisionService`(Java)暴露的核心方法:`acquireOrRenewLock(sessionId, actorSubject)`(按会话寻址,内部按需创建 `MapRevision`)、`releaseLock(revisionId, actorSubject, lockToken)`、`submitOperations(revisionId, actorSubject, lockToken, expectedVersion, operations)` —— `FeatureModule` 直接调用后者完成锁/版本校验,不必自己重新实现这套逻辑。
- 错误码 `LOCK_CONFLICT`(409)、`REVISION_CONFLICT`(409)是前端(M1-4)区分"锁被占用"和"版本落后需要 rebase"这两种不同 UI 提示的依据,不能合并成一个通用错误码。
- `edit_operation.type`/`payload` 的具体取值由 M1-2 定义并文档化,M1-1 的迁移/代码中不出现任何具体类型名。
