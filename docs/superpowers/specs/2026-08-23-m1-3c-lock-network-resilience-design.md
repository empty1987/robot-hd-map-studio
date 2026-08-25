# M1 子阶段 C(第一片):锁冲突 / 断网健壮性收尾 设计规格

## 背景与目标

M1-3 子阶段 B 的四片(WAYPOINT/CHANNEL/DOCK/FACILITY/ZONE,共五类对象)已全部完成,`revision-store`(`useRevisionStore.ts`/`revisionReducers.ts`/`scheduler.ts`)在 M1-1 就已实现锁生命周期(取锁/15s 心跳续期/释放)与自动保存(5s 节流、`operationId` 幂等、`ETag`/版本冲突检测),`LOCK_CONFLICT`/`REVISION_CONFLICT`/网络错误的处理分支在此后每个切片都复用、从未改动。但这些路径此前只有 mock 级别的单元测试覆盖(`useRevisionStore.test.ts` 用 `ApiClientError` 序列模拟各类失败),没有真实浏览器/真实双开窗口/真实断网的端到端验证——而蓝图 10.2 "草稿锁"工作包明确写的验收标准是"双窗口竞争仅一方能写",这条目前没有端到端证据。

核实 M1 退出条件("完整对象链可在同一点云版本复现;锁冲突和断网待提交队列可正确处理")时确认:对象链部分五类几何对象已齐(关系连接留给独立后续切片),但锁冲突/断网这半条退出条件目前只有单元测试证据,缺真实端到端验证。这是子阶段 C 的第一片,聚焦这半条退出条件本身,不涉及撤销/重做、快捷键、图层面板(各自独立后续切片)。

## 前置阅读

无强制前置。本片不改变 `revision-store` 已确立的状态机形状(`LockState`/`SaveStatus` 枚举值不变),只在两个已知的"需要用户手动介入才能恢复"的分支上补自动化,且补一套真实 e2e。

## 范围边界

**做**:
1. **锁冲突自动轮询重试**——`initialize()` 首次取锁就遇到 `LOCK_CONFLICT`(`lockState` 变为 `"conflict"`)时,新增固定 5s 间隔的后台轮询,直到取锁成功(转 `"held"`)或页面关闭(`teardown()` 清理),不再要求用户手动刷新页面。
2. **断网恢复 `online` 事件立即重试**——`saveStatus` 处于 `"retrying"`/`"error"` 且有待提交操作时,监听 `window` 的 `online` 事件,一旦触发就取消当前退避定时器、立即 `flush()`,不等下一个指数退避间隔。
3. **锁冲突文案改为进行时表述**——`describeLockStatus` 的 `"conflict"` 分支体现"正在后台重试",而不是让用户以为页面卡死需要手动刷新。
4. **真实端到端验证(本片的核心交付物)**——Playwright 双浏览器上下文验证锁冲突降级/自动恢复;Playwright `context.setOffline` 验证断网期间的待提交队列在网络恢复后正确重放,不丢失、不重复。

**不做**:
- 撤销/重做、快捷键系统、图层面板——各自独立后续切片
- 关系连接工具——独立后续切片,不属于子阶段 C
- `REVISION_CONFLICT`/`FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT` 分支的行为改动——这三类已有单元测试覆盖且不是"需要用户手动介入才能恢复"的场景,不在本片范围
- 心跳续期失败后的 `"lost"` 状态(已持锁后被抢占)自动重试——`"lost"` 是"曾经持有、现在被别人抢走",与 `"conflict"`(从未持有过)的产品语义不同,是否要自动重新排队取锁需要单独的产品决策,本片不动
- 后端/契约改动——`LOCK_CONFLICT`/`NETWORK_ERROR` 错误码与现有锁续期端点在 M1-1 就已就位

## 架构

不新增模块,扩展 `revision-store` 三个既有文件。

| 模块 | 改动 |
|---|---|
| `revision-store/scheduler.ts` | 新增常量 `LOCK_CONFLICT_RETRY_INTERVAL_MS = 5000`(与 `LOCK_HEARTBEAT_INTERVAL_MS` 同量级);无需新增调度器类型,`createScheduler()` 工厂直接复用 |
| `revision-store/useRevisionStore.ts` | 模块级新增 `conflictRetryScheduler = createScheduler()`(与 `saveScheduler`/`heartbeatScheduler` 同构);`initialize()` 的 catch 分支在 `withLockUnavailable` 之后调用新增的 `scheduleConflictRetry()`;新增 `retryAcquireLock()` 函数(取锁成功走 `withLockAcquired`+`listFeatures`+`scheduleHeartbeat()`,仍冲突则维持 `"conflict"` 并再次 `scheduleConflictRetry()`,受 `generation` 世代计数器保护,模式与 `renewLock()` 一致);`teardown()` 新增 `conflictRetryScheduler.cancel()`;新增 `handleOnline()` 函数与 `initialize()`/`teardown()` 里的 `window.addEventListener("online", ...)`/`removeEventListener` 配对 |
| `revision-store/statusText.ts` | `describeLockStatus` 的 `"conflict"` 分支文案改为体现"正在后台重试"的进行时表述 |

不改 `revisionReducers.ts`——`LockState`/`SaveStatus` 枚举值和现有 reducer 函数形状不变,轮询/在线重试只是"什么时候调用已有的取锁/flush 函数",不是新的状态转移。

## 全局约束

延续 `revision-store` 已确立的约束:

1. **`generation` 世代计数器覆盖新增的两条异步路径**——`retryAcquireLock()`(跨 `await acquireOrRenewLock`)和 `handleOnline()` 触发的 `flush()` 必须和 `renewLock()`/`flush()` 一样,在每次 `await` 之后检查 `generation === myGeneration`,不相等就放弃,不写 state、不重新武装定时器。这是本模块已经踩过坑、写在文件顶部注释里的强制模式,新增代码必须遵守,不能各自发明一套。
2. **轮询与心跳互不干扰**——`conflictRetryScheduler` 只在 `lockState === "conflict"` 期间存在,一旦转为 `"held"` 就交给 `heartbeatScheduler` 接管,两者不会同时武装同一份定时器逻辑。
3. **`online` 事件监听器只在 `initialize()`/`teardown()` 之间存在**——和 `window` 的 `keydown`(`SceneCanvas.tsx`)、`resize` 监听器同一个生命周期管理模式,不能在多次 `initialize()` 调用之间重复注册导致同一次网络恢复触发多次 `flush()`。
4. **`handleOnline()` 不无条件 `flush()`**——只在 `saveStatus` 处于 `"retrying"`/`"error"` 且确有待提交操作(`selectSubmittableOperations(get()).length > 0`)时才取消退避、立即重试,避免在无待提交操作时空转一次网络请求。

## 数据流

### 锁冲突自动恢复(双窗口场景)

```
窗口 A:initialize() → acquireOrRenewLock 成功 → lockState="held",持续 15s 心跳续期
窗口 B(同一会话,后打开):initialize() → acquireOrRenewLock 收到 LOCK_CONFLICT
  → withLockUnavailable → lockState="conflict",lockMessage="编辑锁被占用…(等待锁释放中)"
  → scheduleConflictRetry(5000)
  → [5s 后] retryAcquireLock() → acquireOrRenewLock 仍收到 LOCK_CONFLICT
    → 维持 "conflict",再次 scheduleConflictRetry(5000)
窗口 A:用户关闭页面/离开会话 → teardown() → releaseLock(尽力而为)
窗口 B:[下一次 5s 轮询触发] retryAcquireLock() → acquireOrRenewLock 成功
  → withLockAcquired → lockState="held" → listFeatures 加载对象列表 → scheduleHeartbeat()
  → conflictRetryScheduler 不再被重新调度(转 held 后交给心跳)
```

### 断网重放

```
用户在 create-waypoint 模式下拾取落点 → enqueueOperation(...) → scheduleFlush(5000)
[网络断开] flush() 发起的 submitFeatureOperations 请求失败(非 ApiClientError 或 NETWORK_ERROR)
  → withSaveNetworkError → saveStatus="retrying" → scheduleFlush(networkRetryDelay(attempt))
  → [指数退避持续进行,attempt 递增,请求持续失败]
[网络恢复] 浏览器派发 window "online" 事件
  → handleOnline():saveStatus==="retrying" 且 selectSubmittableOperations 非空
    → saveScheduler.cancel()(取消当前排队的退避定时器)
    → 立即 void flush()
  → submitFeatureOperations 成功 → withSaveSucceeded → saveStatus="saved"
```

## 测试计划

- **单元测试**(`useRevisionStore.test.ts`,mock `ApiClientError` 序列,延续既有测试风格):
  - `initialize()` 首次 `LOCK_CONFLICT` → 轮询 → 第二次仍冲突 → 第三次成功转 `"held"`,断言中间态与最终态
  - `teardown()` 在轮询期间调用 → 断言不再触发后续轮询(用 `vi.useFakeTimers()` 推进时间验证没有新请求)
  - `online` 事件在 `saveStatus==="retrying"` 时触发 → 断言取消旧定时器 + 立即调用 `submitFeatureOperations`(不等指数退避)
  - `online` 事件在 `saveStatus==="idle"`/无待提交操作时触发 → 断言不产生任何请求
  - `generation` 世代保护:轮询/在线重试请求 pending 期间 `teardown()` → resolve 后断言不写入 state、不重新武装定时器(镜像 `renewLock`/`flush` 已有的世代测试用例写法)
- **`statusText.test.ts`**:`describeLockStatus("conflict", ...)` 文案断言更新
- **真实 e2e(Playwright,`registerFixture` 夹具,本片的核心交付物,不允许省略)**:
  1. **双窗口锁冲突** —— 用两个独立 `browserContext` 分别 `goto` 同一 `sessionId`:断言窗口 B 的 `edit-lock-status` 显示只读/等待文案、`tool-bar` 不可见(镜像现有 `canEdit = lockState === "held"` 门控);关闭窗口 A 的页面(触发 `teardown` → 释放锁);断言窗口 B 在合理超时内(轮询间隔 + 余量)自动转为 `edit-lock-status` 显示"持有中"、`tool-bar` 出现。
  2. **断网重放** —— 单窗口内用 `context.setOffline(true)` 断网,创建一个 WAYPOINT(提交失败进入 `retrying`,断言 `save-status` 显示重试文案);`context.setOffline(false)` 恢复网络后,断言在明显短于下一个自然退避间隔的时间内 `save-status` 变为"已保存";`page.reload()` 后断言对象仍在(不丢失、不重复提交两次)。

## 不在范围内

- 撤销/重做、快捷键系统、图层面板——各自独立后续切片
- 关系连接工具——独立后续切片
- `"lost"` 状态(已持锁后被抢占)的自动重新排队——产品决策未定,本片不动
- 心跳续期失败时的用户可见提示优化——`withLockLost` 现有文案("编辑锁已丢失,以下修改未保存")不在本片改动范围

## 交给后续切片的契约

- `conflictRetryScheduler`/`scheduleConflictRetry`/`handleOnline` 建立的"后台自动恢复 + 世代计数器保护"模式,是后续任何需要"暂时失败、条件满足后自动恢复"场景的固定参照实现,不要重新发明一套定时器管理方式。
- 关系连接切片如果需要新的锁/网络相关错误处理分支,应先确认是否已被本片或 M1-1 覆盖,避免重复实现。
