# M1-3 子阶段 A:编辑地基 + WAYPOINT 端到端打通 设计规格

## 背景与目标

M1-2(`FeatureModule` 后端)已完成,`implementation-status.md` 里 M1-3/M1-4(前端三维拾取、编辑工具与保存队列)随之解锁。该里程碑范围很大(拾取 + 5 类编辑工具 + 属性面板 + 保存队列 + 锁 UI + 冲突处理),参照 M1-1(先协议地基)→ M1-2(再业务对象)的节奏拆分成多个子阶段,分别过 spec → plan → 实现。

本文档是**子阶段 A**:把编辑协议地基(编辑锁生命周期、操作批次提交、5 秒节流自动保存、冲突处理)在前端跑通,并选择 `WAYPOINT`(唯一的纯 `Point Z` 类型,无连续折线/多边形的额外几何复杂度)作为首个打通对象,验证"拾取 → 贴地 → 建对象 → 提交 → 保存 → 刷新后仍在"整条链路。子阶段完成后,后续子阶段 B(补齐 `CHANNEL`/`ZONE`/`DOCK`/`FACILITY`/关系连接工具)和子阶段 C(锁冲突/断网健壮性收尾)在这套地基上直接扩展,不重新设计协议层。

## 范围边界

**做**:
- 编辑锁自动获取(进入会话时,`MAP_EDITOR` 角色)、心跳续期、释放
- 操作批次提交协议前端集成(`X-Lock-Token` + `expectedVersion`)
- 点云拾取(复用 `@pnext/three-loader` 的 `PointCloudOctree.pick()`)+ MVP 贴地置信度判定
- `WAYPOINT` 创建 / 编辑 / 删除工具与属性表单
- 5 秒节流自动保存
- 锁冲突 / 版本冲突 / 结构校验错误 / 网络错误的前端处理与用户反馈

**不做**(推给后续子阶段):
- 左侧图层栏(显隐/筛选)——子阶段 A 只有 `WAYPOINT` 一类对象,图层筛选的价值要等多类对象共存时才体现,推到子阶段 B(多类工具上齐时)一起做
- `CHANNEL`/`ZONE`/`DOCK`/`FACILITY` 工具、关系连接工具——子阶段 B
- 密度/法线级贴地置信度检测——子阶段 A 用"pick 命中即可信"的简化判据打通全链路,demo fixture 本身也是稀疏合成点云,精细算法在这个阶段收益有限;真正的密度/法线检测留到后续子阶段
- 问题修复交互——依赖 M2 `ValidationModule`,当前无意义

## 架构

### 模块边界与现状

延续 CLAUDE.md 定义的前端模块边界(`session-shell`/`point-cloud-runtime`/`scene-renderer`/`editor-tools`/`feature-inspector`/`revision-store`/`api-client`)。M0-4 已落地 `session-shell`(会话门控、token 透传)、`scene-renderer`(Three.js 场景、OrbitControls)、`point-cloud-runtime`(manifest/chunk/单层八叉树)、`api-client`(仅 `get`,`ApiClientError`/`describeApiError` 错误映射)。`editor-tools`/`feature-inspector`/`revision-store` 尚不存在,本子阶段新建。

关键复用点:`@pnext/three-loader` 的 `PointCloudOctree` 自带 `pick(renderer, camera, ray, params?)` GPU 拾取方法(返回 `PickPoint{position, normal, pointCloud}` 或 `null`),不需要自己实现射线与点云求交算法。

| 模块 | 改动 |
|---|---|
| `api-client` | 新增 `post`/`delete` 方法;`describeApiError` 补 `LOCK_CONFLICT`/`REVISION_CONFLICT`/`FEATURE_CONFLICT`/`FEATURE_VALIDATION_ERROR` 分支(现状里这四个错误码会落入 `default:"发生未知错误"`);新增 `revisionApi.ts` 封装 `acquireOrRenewLock`/`releaseLock`/`submitFeatureOperations`/`listFeatures` |
| `revision-store`(新建) | Zustand store:`lockState`(`idle/acquiring/held/conflict/lost`)、`revisionId`/`version`/`lockToken`/`expiresAt`、`pendingOperations[]`、`saveStatus`(`saved/saving/retrying/error`)。纯函数:节流批处理器、rebase 重放逻辑、心跳定时器调度 |
| `point-cloud-runtime` | 新增 `pickGround.ts`:封装 `PointCloudOctree.pick()`,MVP 判定——命中返回 `{position, normal, confident:true}`,未命中返回 `{confident:false}` |
| `editor-tools`(新建) | 工具状态机(`select`/`create-waypoint`);`WAYPOINT` 创建交互(点击画布 → 拾取 → 生成本地临时对象 + `CREATE_FEATURE` 操作 → 打开表单);选中/编辑已有 `WAYPOINT`(`UPDATE_FEATURE`)、删除(`DELETE_FEATURE`) |
| `feature-inspector`(新建) | `WAYPOINT` 属性表单:`taskType`(枚举下拉)/`label`(文本)/`headingDeg`(数值输入);删除前二次确认 |
| `scene-renderer` | 新增 `WAYPOINT` marker 渲染(占位几何体 + 航向指示,不做精细模型);画布点击事件桥接到 `editor-tools` |
| `SessionTopBar` | 新增锁状态展示(持有中/被占用/剩余时间)、保存状态徽标 |

### 与后端契约的对应关系

复用 M1-1/M1-2 已定义、未修改的端点(`RevisionController`/`FeatureController`):

- `POST /api/v1/map-sessions/{sessionId}/revision/lock` → `AcquireLockResponse{revisionId, lockToken, expiresAt, version}`,锁 TTL **45 秒**(以 `RevisionService.LOCK_TTL` 代码为准,不是蓝图文档写的 30 分钟)
- `DELETE /api/v1/map-revisions/{revisionId}/lock`(header `X-Lock-Token`)
- `POST /api/v1/map-revisions/{revisionId}/feature-operations`(header `X-Lock-Token`,body `SubmitOperationsRequest{expectedVersion, operations}`)→ `SubmitOperationsResponse{version, appliedCount}`
- `GET /api/v1/map-revisions/{revisionId}/features` → `SemanticFeature[]`
- `GET /api/v1/map-revisions/{revisionId}` → `MapRevision`

`packages/contracts` 已生成上述全部 TS 类型(`MapRevision`/`AcquireLockResponse`/`EditOperationInput`/`SubmitOperationsRequest/Response`/`SemanticFeature`),前端直接 `import type {...} from "@hdmap/contracts"`,不重复定义。

`WAYPOINT` 的 `CREATE_FEATURE` payload 需满足后端 `FeatureStructuralValidator` 要求:`geometry.type === "Point"`、`coordinates` 为 `[x,y,z]` 三元组;`properties` 必须含 `taskType`/`label`/`headingDeg`。

## 全局约束

1. 编辑锁令牌(`lockToken`)只存在于 `revision-store` 的内存状态(Zustand,非 persist 中间件),不写入 localStorage/sessionStorage,不出现在 URL——与 M0-4 已确立的 token 处理原则一致。
2. 拾取、贴地判定失败(`confident:false`)时,工具必须显示阻塞提示并拒绝创建对象,不得虚构一个 Z 值(蓝图核心不变量 #6)。
3. 前端不做任何"通过/失败"质量判定;`WAYPOINT` 创建阶段的贴地置信度检查是几何前置条件(能不能确定一个 3D 坐标),不是质量校验。
4. `pendingOperations` 中每一条的 `operationId` 由前端生成一次并固定不变——重试、rebase 重放时复用同一个 `operationId`,依赖后端已实现的幂等语义,不产生重复对象。
5. `revision-store` 不直接操作 Three.js 场景对象或相机状态(CLAUDE.md 模块边界:"不混入相机和渲染对象");场景更新由 `scene-renderer` 订阅 store 状态后自行处理。
6. `editor-tools` 不直接发起 HTTP 请求;所有写操作经 `revision-store` 的 `pendingOperations` 队列统一提交,保证节流规则单一实现。

## 数据流

### 编辑锁生命周期

```
会话页加载完成(复用 M0-4 只读浏览基础)
  → MAP_EDITOR 自动 POST .../revision/lock
    成功 → revision-store: lockState=held, 存 lockToken/revisionId/version/expiresAt
           → 启动续期定时器(在 45s TTL 内每 15s 心跳续期一次)
           → 编辑工具栏可用
    LOCK_CONFLICT → revision-store: lockState=conflict
           → 降级为只读模式(复用 M0-4 已有只读渲染路径),显示"编辑锁被占用"

续期定时器触发 → POST .../revision/lock(同一端点,同一 sessionId)
  成功 → 更新 expiresAt
  LOCK_CONFLICT(已被抢占) → lockState=lost → 降级只读,pendingOperations 保留但停止自动提交,
    提示用户"编辑锁已丢失,以下修改未保存"

离开会话 / 组件卸载 → DELETE .../lock(尽力而为,不阻塞卸载)
```

### WAYPOINT 创建

```
用户选中 "创建任务点" 工具 → 点击画布
  → SceneCanvas 把点击的屏幕坐标转换为 NDC → 调用 point-cloud-runtime.pickGround()
    confident:false(pick 未命中) → 阻塞提示"无法确定落点",不创建对象
    confident:true → editor-tools 生成本地临时 WAYPOINT(乐观渲染,marker 立即出现)
                    → feature-inspector 打开属性表单(taskType/label/headingDeg,headingDeg 默认取 0)
用户确认表单
  → 生成 EditOperationInput{operationId: uuid(), type: "CREATE_FEATURE",
      payload: {featureId: uuid(), featureType: "WAYPOINT", geometry, properties}}
  → 推入 revision-store.pendingOperations
```

### 自动保存(5 秒节流)与冲突处理

```
pendingOperations 非空 → 5 秒节流定时器到期(队列有新增操作时重新计时,与 debounce 语义一致)
  → saveStatus=saving → POST feature-operations(X-Lock-Token + expectedVersion=当前 version)
    成功 → 更新 version = response.version;标记本批 operations 为已提交(从待发送队列移出,
           保留在"已发送但用于渲染"的本地状态)→ saveStatus=saved
    LOCK_CONFLICT → 尝试重新 POST .../revision/lock 取锁
        重新取锁成功 → 更新 lockToken,下一轮节流重试提交
        取锁失败 → lockState=lost,整体降级只读,pendingOperations 保留,saveStatus=error,
                   提示用户锁已丢失
    REVISION_CONFLICT → GET revision + GET features 刷新本地 version 与已提交对象状态
        → 用新 version 重放 pendingOperations(operationId 不变,幂等安全)
        → saveStatus=retrying,下一轮节流重新提交
    FEATURE_VALIDATION_ERROR → 定位到触发该操作的表单,展示错误信息,不清空用户输入,
        该操作从自动提交队列移出(需要用户修正后手动重新确认),不参与后续自动重试
    FEATURE_CONFLICT → 理论上不应发生(featureId 由前端 uuid 生成),出现则记录日志、
        提示"对象 ID 冲突",不重试(重试无法自行恢复,需人工介入)
    NETWORK_ERROR → pendingOperations 原样保留,saveStatus=retrying,指数退避后重试整批,
        SessionTopBar 显示"网络中断,待重试"
```

## 组件设计

对照蓝图 UI 区域(`docs/Web_HD_Map_Studio_MVP_直接3D编辑器规格.md` 第 2 节):

- **顶部会话栏**(`SessionTopBar` 扩展):新增编辑锁状态(持有中 / 被占用 / 剩余秒数)、保存状态徽标(已保存 / 保存中 / 网络中断待重试)
- **中央三维画布**:工具切换(选择 / 创建任务点),`WAYPOINT` marker 渲染(占位几何体 + 航向箭头方向),选中态高亮
- **右侧属性检查器**(`feature-inspector` 新建):`WAYPOINT` 表单,删除按钮 + 二次确认弹窗
- 左侧图层栏、底部状态条的图层/工具细节展示——推到子阶段 B(见"范围边界")

## 测试计划

- **单元测试**(纯函数,Vitest):
  - `pickGround` 判定分支(命中 → confident,未命中 → 不 confident)
  - `pendingOperations` 节流触发时机、rebase 重放后 `operationId` 保持不变
  - `describeApiError` 新增的四个错误码分支
- **组件测试**(Vitest + Testing Library):
  - 锁冲突时画布降级为只读(不显示编辑工具)
  - `WAYPOINT` 表单必填校验(`taskType`/`label`/`headingDeg` 缺失时阻止提交)
  - 保存状态条在 saved/saving/retrying/error 之间的展示切换
- **集成/e2e**(Playwright,需 `docker compose` 全栈,复用 M0-5 `seedDemoFixture` 夹具):
  - `MAP_EDITOR` 打开会话 → 自动取锁成功 → 创建一个 `WAYPOINT` → 等待自动保存完成 → 刷新页面 → `WAYPOINT` 仍在(验证协议闭环:拾取 → 提交 → 持久化 → 查询回读一致)
  - 无编辑角色 / 令牌打开会话 → 保持只读,不显示编辑工具(复用 M0-4 已验证的只读路径,确认新增编辑代码不破坏原有只读行为)

## 不在范围内(留到子阶段 B/C 或 M2)

- `CHANNEL`/`ZONE`/`DOCK`/`FACILITY` 工具、关系连接工具——子阶段 B
- 左侧图层栏——子阶段 B(多类对象共存时一起做)
- 密度/法线级贴地置信度检测——当前用"pick 命中即可信"简化判据
- 锁冲突 UI 的精细化(如显示占用者身份)、断网重试的指数退避参数调优、完整的"恢复最近保存版本"动作——子阶段 C
- 问题修复交互、`validation-panel`——依赖 M2 `ValidationModule`

## 交给后续子阶段的契约

- `revision-store` 的 `pendingOperations` 队列 + 节流提交器是子阶段 B 新增 `CHANNEL`/`ZONE`/`DOCK`/`FACILITY`/关系工具的唯一写入入口,新工具只需生成符合各自 payload 形状的 `EditOperationInput` 推入队列,不需要重新实现提交/冲突处理逻辑。
- `pickGround` 返回的 `{position, normal, confident}` 形状是子阶段 B 其余工具(`CHANNEL` 连续落点、`ZONE` 闭合环等)复用拾取能力的固定接口;子阶段 C 如果要做密度/法线级判定,只需替换 `confident` 的计算逻辑,不改变调用方接口。
- `editor-tools` 的工具状态机(`select`/`create-waypoint`)在子阶段 B 直接扩展新增 `create-channel`/`create-zone`/`create-dock`/`create-facility`/`connect-relation` 等状态,不重新设计状态机结构。
