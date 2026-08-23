# M1 子阶段 C(第一片:锁冲突/断网健壮性收尾)Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 `revision-store` 的两个"需要用户手动介入才能恢复"的分支变成自动恢复——锁被占用时后台轮询直到可编辑,断网时网络一恢复就立即重试——并用真实 Playwright 双窗口/断网测试验证蓝图 10.2 "双窗口竞争仅一方能写"这条此前只有 mock 单元测试证据的验收标准。

**Architecture:** 不新增模块,扩展 `apps/studio-web/src/revision-store` 下已有的 `useRevisionStore.ts`/`scheduler.ts`/`statusText.ts` 三个文件。锁冲突轮询复用已有的 `createScheduler()` 定时器原语,和心跳续期(`heartbeatScheduler`)、自动保存节流(`saveScheduler`)同构;断网重试复用已有的 `flush()` 提交函数,只是新增一个更早触发它的信号源(`window` 的 `online` 事件)。两条新路径都必须遵守文件里已有的 `generation` 世代计数器保护模式。

**Tech Stack:** TypeScript, Zustand(`useRevisionStore`), Vitest(`vi.useFakeTimers`/`vi.advanceTimersByTimeAsync`/`vi.waitFor`), Playwright(真实 Docker Compose 全栈 e2e)。

**Spec:** [docs/superpowers/specs/2026-08-23-m1-3c-lock-network-resilience-design.md](../specs/2026-08-23-m1-3c-lock-network-resilience-design.md)

## Global Constraints

- **`generation` 世代计数器必须覆盖新增的两条异步路径**——`retryAcquireLock()`(跨 `await acquireOrRenewLock`)和 `handleOnline()` 触发的 `flush()`,每次 `await` 之后必须检查 `generation === myGeneration`,不相等就放弃,不写 state、不重新武装定时器。这是 `useRevisionStore.ts` 文件顶部注释里写明的强制模式(第 58-68 行),`renewLock()`/`flush()` 已经这么做,新增代码不能自己发明一套。
- **轮询与心跳互不干扰**——`conflictRetryScheduler` 只在 `lockState === "conflict"` 期间存在,一旦转为 `"held"` 就交给 `heartbeatScheduler` 接管。
- **`online` 事件监听器只在 `initialize()`/`teardown()` 之间存在**——和现有的 `resize`/`keydown` 监听器同一个生命周期管理模式(参照 `SceneCanvas.tsx`),不能跨多次 `initialize()` 重复注册。
- **`handleOnline()` 不无条件 `flush()`**——只在 `saveStatus` 处于 `"retrying"`/`"error"` 且 `selectSubmittableOperations(get()).length > 0` 时才取消退避、立即重试。
- 不改后端/契约,`LOCK_CONFLICT`/`NETWORK_ERROR` 错误码在 M1-1 就已就位。
- 不改 `LockState`/`SaveStatus` 枚举值,不改现有 reducer 函数签名——`revisionReducers.ts` 本次不动。
- 全部新增 TypeScript 文件/导入用 `.js` 后缀(项目既有惯例,ESM + `moduleResolution: bundler`)。
- 每个任务完成后跑 `pnpm --filter studio-web run test`、`pnpm --filter studio-web run typecheck`、根目录 `pnpm run lint`,三者必须 0 error 才能进入下一个任务。

---

### Task 1: 锁冲突自动轮询重试

**Files:**
- Modify: `apps/studio-web/src/revision-store/scheduler.ts`(新增常量)
- Modify: `apps/studio-web/src/revision-store/useRevisionStore.ts`(新增 `conflictRetryScheduler`、`scheduleConflictRetry()`、`retryAcquireLock()`;修改 `initialize()` 的 catch 分支;修改 `teardown()`)
- Test: `apps/studio-web/src/revision-store/useRevisionStore.test.ts`

**Interfaces:**
- Consumes: `createScheduler()`(`./scheduler.js`,已存在,签名 `(): { schedule(fn: () => void, delayMs: number): void; cancel(): void }`);`acquireOrRenewLock(client, sessionId)`(`../api-client/revisionApi.js`,已存在);`withLockAcquired(state, response)`/`withLockUnavailable(state, message)`(`./revisionReducers.js`,已存在,签名不变);`listFeatures(client, revisionId)`(已存在)
- Produces:无新导出——`conflictRetryScheduler`/`scheduleConflictRetry`/`retryAcquireLock` 是 `useRevisionStore.ts` 内部闭包变量/函数,不导出。后续任务(Task 2)复用同一个闭包作用域里已有的 `flush`/`get`/`set`。

- [ ] **Step 1: 写失败测试——锁冲突后自动轮询,第二次仍冲突,第三次成功转 held**

在 `apps/studio-web/src/revision-store/useRevisionStore.test.ts` 里,紧跟在现有的 `it("initialize degrades to conflict lockState when the lock is unavailable", ...)` 用例(第 84-95 行)之后插入:

```typescript
  it("automatically retries acquiring the lock while conflict, and succeeds once the other window releases it", async () => {
    acquireOrRenewLock
      .mockRejectedValueOnce(
        new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
      )
      .mockRejectedValueOnce(
        new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
      )
      .mockResolvedValueOnce(lockResponse);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    expect(useRevisionStore.getState().lockState).toBe("conflict");
    expect(acquireOrRenewLock).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_CONFLICT_RETRY_INTERVAL_MS);
    });
    expect(useRevisionStore.getState().lockState).toBe("conflict");
    expect(acquireOrRenewLock).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_CONFLICT_RETRY_INTERVAL_MS);
    });
    expect(useRevisionStore.getState().lockState).toBe("held");
    expect(useRevisionStore.getState().revisionId).toBe("rev-1");
    expect(acquireOrRenewLock).toHaveBeenCalledTimes(3);
  });

  it("stops polling for the lock after teardown()", async () => {
    acquireOrRenewLock.mockRejectedValue(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    expect(useRevisionStore.getState().lockState).toBe("conflict");

    act(() => {
      useRevisionStore.getState().teardown();
    });
    acquireOrRenewLock.mockClear();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_CONFLICT_RETRY_INTERVAL_MS * 3);
    });
    expect(acquireOrRenewLock).not.toHaveBeenCalled();
  });

  it("discards a stale in-flight conflict retry after teardown() + re-initialize() for a different session", async () => {
    acquireOrRenewLock.mockRejectedValueOnce(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-old", "token-old");
    });
    expect(useRevisionStore.getState().lockState).toBe("conflict");

    // 轮询请求卡住未 resolve。
    let resolveRetry!: (value: AcquireLockResponse) => void;
    const retryPromise = new Promise<AcquireLockResponse>((resolve) => {
      resolveRetry = resolve;
    });
    acquireOrRenewLock.mockReturnValueOnce(retryPromise);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_CONFLICT_RETRY_INTERVAL_MS);
    });

    // 旧请求还没返回,调用方就已经 teardown() 并为一个不同的 session 重新 initialize()。
    act(() => {
      useRevisionStore.getState().teardown();
    });
    acquireOrRenewLock.mockRejectedValueOnce(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );
    await act(async () => {
      await useRevisionStore.getState().initialize("session-new", "token-new");
    });
    expect(useRevisionStore.getState().revisionId).toBeNull();

    // 旧的轮询请求终于 resolve——不应该覆盖新会话的 conflict 状态,也不应该重新武装轮询。
    await act(async () => {
      resolveRetry(lockResponse);
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(useRevisionStore.getState().revisionId).toBeNull();
    expect(useRevisionStore.getState().lockState).toBe("conflict");
  });
```

在文件顶部 import 区(第 9 行)把:

```typescript
import { LOCK_HEARTBEAT_INTERVAL_MS, networkRetryDelay } from "./scheduler.js";
```

改成:

```typescript
import {
  LOCK_CONFLICT_RETRY_INTERVAL_MS,
  LOCK_HEARTBEAT_INTERVAL_MS,
  networkRetryDelay,
} from "./scheduler.js";
```

- [ ] **Step 2: 跑测试确认失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: 新增的 3 个用例 FAIL(`LOCK_CONFLICT_RETRY_INTERVAL_MS` 不存在导致导入报错,或轮询行为不存在导致断言失败)。

- [ ] **Step 3: 在 scheduler.ts 新增常量**

在 `apps/studio-web/src/revision-store/scheduler.ts` 里,`LOCK_HEARTBEAT_INTERVAL_MS` 那一行(第 32 行)之后新增:

```typescript
/** 锁冲突(lockState="conflict")时后台轮询重新取锁的间隔,与心跳续期同一量级。 */
export const LOCK_CONFLICT_RETRY_INTERVAL_MS = 5000;
```

- [ ] **Step 4: 在 useRevisionStore.ts 实现轮询逻辑**

在 `apps/studio-web/src/revision-store/useRevisionStore.ts` 里,模块级变量区(第 52-56 行,`saveScheduler`/`heartbeatScheduler` 声明处)新增一行:

```typescript
const conflictRetryScheduler = createScheduler();
```

在 `create<RevisionStore>((set, get) => { ... })` 闭包内,`scheduleHeartbeat()`(第 71-75 行)之前新增:

```typescript
  function scheduleConflictRetry() {
    conflictRetryScheduler.schedule(() => {
      void retryAcquireLock();
    }, LOCK_CONFLICT_RETRY_INTERVAL_MS);
  }

  async function retryAcquireLock() {
    const myGeneration = generation;
    if (!client || !currentSessionId || get().lockState !== "conflict") {
      return;
    }
    const activeClient = client;
    const activeSessionId = currentSessionId;
    try {
      const lockResponse = await acquireOrRenewLock(activeClient, activeSessionId);
      if (generation !== myGeneration) {
        return;
      }
      set(withLockAcquired(get(), lockResponse));
      scheduleHeartbeat();
      const features = await listFeatures(activeClient, lockResponse.revisionId);
      if (generation !== myGeneration) {
        return;
      }
      set(withFeaturesLoaded(get(), features));
    } catch (error) {
      if (generation !== myGeneration) {
        return;
      }
      if (error instanceof ApiClientError) {
        set(withLockUnavailable(get(), describeApiError(error)));
        scheduleConflictRetry();
        return;
      }
      // 非 ApiClientError 的未知异常:和 renewLock() 的瞬时错误处理一致,按原间隔重试
      // 而不是让轮询永久停止。
      scheduleConflictRetry();
    }
  }
```

修改 `initialize()`(现有第 249-280 行)的 catch 分支,把:

```typescript
      } catch (error) {
        if (generation !== myGeneration) {
          return;
        }
        if (error instanceof ApiClientError) {
          set(withLockUnavailable(get(), describeApiError(error)));
          return;
        }
        throw error;
      }
```

改成:

```typescript
      } catch (error) {
        if (generation !== myGeneration) {
          return;
        }
        if (error instanceof ApiClientError) {
          set(withLockUnavailable(get(), describeApiError(error)));
          scheduleConflictRetry();
          return;
        }
        throw error;
      }
```

修改 `teardown()`(现有第 282-298 行),在 `saveScheduler.cancel();`/`heartbeatScheduler.cancel();` 那两行之后新增一行:

```typescript
      conflictRetryScheduler.cancel();
```

- [ ] **Step 5: 跑测试确认通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: 全部用例(含 Step 1 新增的 3 个)PASS。

- [ ] **Step 6: 跑完整验证**

Run:
```bash
pnpm --filter studio-web run test
pnpm --filter studio-web run typecheck
pnpm run lint
```
Expected: 三者均 0 error。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/revision-store/scheduler.ts apps/studio-web/src/revision-store/useRevisionStore.ts apps/studio-web/src/revision-store/useRevisionStore.test.ts
git commit -m "feat(studio-web): 锁被占用时自动轮询重试取锁,不再要求用户手动刷新"
```

---

### Task 2: 断网恢复 online 事件立即重试

**Files:**
- Modify: `apps/studio-web/src/revision-store/useRevisionStore.ts`(新增 `handleOnline()`,`initialize()`/`teardown()` 新增 `online` 事件监听器的注册/移除)
- Test: `apps/studio-web/src/revision-store/useRevisionStore.test.ts`

**Interfaces:**
- Consumes: `saveScheduler`(模块级闭包变量,已存在,`.cancel()` 方法);`selectSubmittableOperations(state)`(`./revisionReducers.js`,已存在,签名 `(state: RevisionState) => EditOperationInput[]`);`flush()`(Task 1 之前就已存在的闭包函数,本任务不改签名)
- Produces:无新导出。

- [ ] **Step 1: 写失败测试——online 事件在 retrying 时触发立即重试**

在 `useRevisionStore.test.ts` 里,紧跟在 Task 1 新增的三个用例之后插入:

```typescript
  it("retries immediately on the browser online event instead of waiting for the next backoff interval", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations
      .mockRejectedValueOnce(
        new ApiClientError({
          code: "NETWORK_ERROR",
          message: "网络连接失败",
          status: null,
          traceId: null,
        }),
      )
      .mockResolvedValueOnce({ version: 1, appliedCount: 1 });

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000); // 首次提交失败,进入 retrying 状态并排队退避重试
    });
    expect(useRevisionStore.getState().saveStatus).toBe("retrying");
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);

    // 网络恢复:触发 online 事件,不等下一个(远长于 5000ms 的)指数退避间隔。
    await act(async () => {
      window.dispatchEvent(new Event("online"));
      await Promise.resolve();
    });

    expect(submitFeatureOperations).toHaveBeenCalledTimes(2);
    await vi.waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(1);
  });

  it("ignores the online event when there is nothing pending to submit", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    expect(useRevisionStore.getState().saveStatus).toBe("idle");

    await act(async () => {
      window.dispatchEvent(new Event("online"));
      await Promise.resolve();
    });

    expect(submitFeatureOperations).not.toHaveBeenCalled();
  });

  it("does not react to the online event after teardown()", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockRejectedValue(
      new ApiClientError({
        code: "NETWORK_ERROR",
        message: "网络连接失败",
        status: null,
        traceId: null,
      }),
    );
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(useRevisionStore.getState().saveStatus).toBe("retrying");

    act(() => {
      useRevisionStore.getState().teardown();
    });
    submitFeatureOperations.mockClear();

    await act(async () => {
      window.dispatchEvent(new Event("online"));
      await Promise.resolve();
    });
    expect(submitFeatureOperations).not.toHaveBeenCalled();
  });
```

- [ ] **Step 2: 跑测试确认失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: 新增的 3 个用例 FAIL(第一个用例断言 `submitFeatureOperations` 被调用 2 次但实际仍是 1 次,因为 online 事件目前没有任何监听器)。

- [ ] **Step 3: 实现 handleOnline 与监听器生命周期**

在 `useRevisionStore.ts` 的闭包内,`scheduleFlush()`(紧邻 `flush()` 之前)附近新增:

```typescript
  function handleOnline() {
    const state = get();
    if (
      (state.saveStatus === "retrying" || state.saveStatus === "error") &&
      selectSubmittableOperations(state).length > 0
    ) {
      saveScheduler.cancel();
      void flush();
    }
  }
```

修改 `initialize()`,在 `set(withAcquiring(get()));`(第 256 行)之后新增:

```typescript
      window.addEventListener("online", handleOnline);
```

修改 `teardown()`,在 `heartbeatScheduler.cancel();`/`conflictRetryScheduler.cancel();` 之后新增:

```typescript
      window.removeEventListener("online", handleOnline);
```

- [ ] **Step 4: 跑测试确认通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: 全部用例 PASS。

- [ ] **Step 5: 跑完整验证**

Run:
```bash
pnpm --filter studio-web run test
pnpm --filter studio-web run typecheck
pnpm run lint
```
Expected: 三者均 0 error。

- [ ] **Step 6: Commit**

```bash
git add apps/studio-web/src/revision-store/useRevisionStore.ts apps/studio-web/src/revision-store/useRevisionStore.test.ts
git commit -m "feat(studio-web): 网络恢复(online 事件)时立即重试待提交操作,不等下一个退避间隔"
```

---

### Task 3: 锁冲突文案改为进行时表述

**Files:**
- Modify: `apps/studio-web/src/revision-store/statusText.ts:23-24`
- Test: `apps/studio-web/src/revision-store/statusText.test.ts`

**Interfaces:**
- Consumes: 无新依赖。
- Produces: `describeLockStatus` 的返回值形状不变(仍是 `string`),只改 `"conflict"` 分支的具体文案内容——后续任务/既有调用方(`App.tsx`)不需要跟着改。

- [ ] **Step 1: 更新失败测试**

在 `apps/studio-web/src/revision-store/statusText.test.ts` 里,把:

```typescript
  it("shows a read-only message for conflict", () => {
    expect(describeLockStatus("conflict", null, 0)).toContain("只读");
  });
```

改成:

```typescript
  it("shows a read-only message for conflict that indicates the background retry is in progress", () => {
    expect(describeLockStatus("conflict", null, 0)).toContain("只读");
    expect(describeLockStatus("conflict", null, 0)).toContain("等待锁释放");
  });
```

- [ ] **Step 2: 跑测试确认失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/statusText.test.ts`
Expected: FAIL(当前文案里没有"等待锁释放"这几个字)。

- [ ] **Step 3: 更新文案**

在 `apps/studio-web/src/revision-store/statusText.ts` 里,把:

```typescript
    case "conflict":
      return "编辑锁被占用,当前为只读模式";
```

改成:

```typescript
    case "conflict":
      return "编辑锁被占用,当前为只读模式(正在自动等待锁释放…)";
```

- [ ] **Step 4: 跑测试确认通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/statusText.test.ts`
Expected: PASS。

- [ ] **Step 5: 跑完整验证**

Run:
```bash
pnpm --filter studio-web run test
pnpm --filter studio-web run typecheck
pnpm run lint
```
Expected: 三者均 0 error。

- [ ] **Step 6: Commit**

```bash
git add apps/studio-web/src/revision-store/statusText.ts apps/studio-web/src/revision-store/statusText.test.ts
git commit -m "fix(studio-web): 锁冲突文案改为进行时表述,体现正在后台自动重试"
```

---

### Task 4: e2e——双窗口锁冲突自动降级与自动恢复

**Files:**
- Create: `apps/studio-web/e2e/lock-conflict.spec.ts`

**Interfaces:**
- Consumes: `registerFixture()`(`./registerFixture.js`,已存在,返回 `{sessionId, viewerToken, wrongRoleToken, reviewerToken}`);Playwright `Browser.newContext()`/`BrowserContext.newPage()`(标准 API,用于模拟两个独立浏览器窗口)
- Produces: 无(e2e 用例是叶子节点,不被其它任务消费)。

- [ ] **Step 1: 写 e2e 用例**

创建 `apps/studio-web/e2e/lock-conflict.spec.ts`:

```typescript
import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("lock conflict across two windows", () => {
  test("second window degrades to read-only, then auto-recovers once the first window releases the lock", async ({
    browser,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    const contextA = await browser.newContext();
    const pageA = await contextA.newPage();
    await pageA.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageA.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 10_000,
    });

    const contextB = await browser.newContext();
    const pageB = await contextB.newPage();
    await pageB.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读", {
      timeout: 10_000,
    });
    await expect(pageB.getByTestId("tool-bar")).not.toBeAttached();

    // 导航离开(而不是直接关闭 context/page)——只有触发 SPA 的组件卸载 effect
    // cleanup 才会调用 revision-store 的 teardown() → releaseLock(),直接关闭
    // 浏览器上下文不会执行页面内的 JS cleanup。
    await pageA.goto("about:blank");

    // 锁冲突轮询间隔是 5s(LOCK_CONFLICT_RETRY_INTERVAL_MS),给足余量。
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 15_000,
    });
    await expect(pageB.getByTestId("tool-bar")).toBeVisible();

    await contextA.close();
    await contextB.close();
  });

  test("second window's tool-bar stays hidden the whole time it is read-only", async ({
    browser,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    const contextA = await browser.newContext();
    const pageA = await contextA.newPage();
    await pageA.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageA.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 10_000,
    });

    const contextB = await browser.newContext();
    const pageB = await contextB.newPage();
    await pageB.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读", {
      timeout: 10_000,
    });

    // 等一个轮询周期以上,确认在锁仍被占用期间工具栏始终不出现(不是短暂闪现)。
    await pageB.waitForTimeout(6_000);
    await expect(pageB.getByTestId("tool-bar")).not.toBeAttached();
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读");

    await contextA.close();
    await contextB.close();
  });
});
```

- [ ] **Step 2: 确认全栈环境已启动**

Run: `docker compose -f infra/compose/docker-compose.yml ps`
Expected: `studio-api`/`asset-worker`/`postgres`/`minio` 均为 `healthy`(若未启动,按 README.md 的 `demo:m0`/`docker compose up` 流程先启动)。

- [ ] **Step 3: 跑 e2e 确认通过**

Run: `pnpm --filter studio-web exec playwright test e2e/lock-conflict.spec.ts`
Expected: 2 个用例 PASS。如果第一个用例在 `pageA.goto("about:blank")` 之后超时,先用 `--debug` 或临时把 `timeout` 调大到 20000ms 确认是时序问题还是真实回归,不要盲目加大超时掩盖问题。

- [ ] **Step 4: Commit**

```bash
git add apps/studio-web/e2e/lock-conflict.spec.ts
git commit -m "test(studio-web): 双窗口锁冲突自动降级与自动恢复的真实 e2e 用例"
```

---

### Task 5: e2e——断网重放

**Files:**
- Create: `apps/studio-web/e2e/network-resilience.spec.ts`

**Interfaces:**
- Consumes: `registerFixture()`(同 Task 4);Playwright `BrowserContext.setOffline(boolean)`(标准 API)
- Produces: 无。

- [ ] **Step 1: 写 e2e 用例**

创建 `apps/studio-web/e2e/network-resilience.spec.ts`:

```typescript
import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("network resilience", () => {
  test("a WAYPOINT created while offline is submitted immediately once the network comes back", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.context().setOffline(true);

    await page.getByRole("button", { name: "创建任务点" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // (560,308) 是 waypoint-editing.spec.ts 里已验证过、在 multi-chunk-cloud.pcd
    // 默认取景下稳定命中点云簇的坐标。
    await canvas.click({ position: { x: 560, y: 308 } });
    await expect(page.getByTestId("waypoint-form")).toBeVisible();
    await page.getByRole("button", { name: "确认创建" }).click();

    // 断网期间提交失败,自动保存进入退避重试状态。
    await expect(page.getByTestId("save-status")).toContainText("网络中断", { timeout: 10_000 });

    const offlineElapsedMs = Date.now();
    await page.context().setOffline(false);

    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 5_000 });
    // 5s 内完成断言:证明是 online 事件触发的立即重试,不是恰好等到了下一个
    // (远长于 5s 的)指数退避间隔——如果这个断言变脆弱,说明重试确实没有被
    // online 事件提前触发,不要通过放宽超时掩盖回归。
    expect(Date.now() - offlineElapsedMs).toBeLessThan(5_000);

    await expect(page.getByTestId("status-bar")).toContainText("任务点:1");

    await page.reload();
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    // 断网重放不应该丢失也不应该重复提交:重放后仍是恰好 1 个任务点。
    await expect(page.getByTestId("status-bar")).toContainText("任务点:1", { timeout: 10_000 });
  });
});
```

- [ ] **Step 2: 确认全栈环境已启动**

Run: `docker compose -f infra/compose/docker-compose.yml ps`
Expected: 同 Task 4 Step 2。

- [ ] **Step 3: 跑 e2e 确认通过**

Run: `pnpm --filter studio-web exec playwright test e2e/network-resilience.spec.ts`
Expected: 1 个用例 PASS。如果 `expect(Date.now() - offlineElapsedMs).toBeLessThan(5_000)` 失败,先确认 Task 2 的 `handleOnline()` 是否真的被注册/触发(用 `page.on("console", ...)` 或临时加一行 `console.log` 排查,不要直接放宽这个断言的阈值,那会让这条用例失去验证"立即重试"这个能力的意义)。

- [ ] **Step 4: Commit**

```bash
git add apps/studio-web/e2e/network-resilience.spec.ts
git commit -m "test(studio-web): 断网期间创建对象、网络恢复后立即重放提交的真实 e2e 用例"
```

---

### Task 6: 更新 docs/implementation-status.md

**Files:**
- Modify: `docs/implementation-status.md`

**Interfaces:**
- Consumes: 无代码依赖,只读 Task 1-5 的完成情况和 `pnpm --filter studio-web run test`/`e2e` 的最终计数。
- Produces: 无(文档任务)。

- [ ] **Step 1: 统计最终测试数**

Run:
```bash
pnpm --filter studio-web run test
pnpm --filter studio-web run typecheck
pnpm run lint
pnpm --filter studio-web exec playwright test e2e/lock-conflict.spec.ts e2e/network-resilience.spec.ts
```
记录 test files/tests 数量、e2e 用例数量,供下一步写入文档。

- [ ] **Step 2: 在里程碑总览表更新本片状态**

在 `docs/implementation-status.md` 的里程碑总览表里,把:

```markdown
| M1-3 子阶段 B(关系连接)、子阶段 C、M1-4 | 对象间关系连接工具(前端未开始,后端 FeatureRelationEntity/Repository 已在 M1-2 就位)、锁冲突/断网健壮性的真实 e2e 验证、撤销重做/图层/快捷键等编辑体验 | 🔒 锁定(未启动) |
```

改成:

```markdown
| M1 子阶段 C(第一片:锁冲突/断网健壮性收尾) | 锁冲突自动轮询重试、断网 online 事件立即重试、真实双窗口/断网 e2e 验证 | ✅ 完成(6 个提交,revisionReducers.ts/后端/契约零改动,`<Step 1 统计的 test files/tests 数字>`,新增 3 个真实全栈 e2e 全部通过) |
| M1 子阶段 C(关系连接、撤销重做、快捷键、图层面板)、M1-4 | 对象间关系连接工具(前端未开始,后端 FeatureRelationEntity/Repository 已在 M1-2 就位)、撤销重做/快捷键/图层等编辑体验 | 🔒 锁定(未启动) |
```

(把 `<Step 1 统计的 test files/tests 数字>` 替换成 Step 1 实际跑出的数字,格式参照本文件里 CHANNEL/DOCK/FACILITY 章节已有的"XX test files,**XX tests,0 failures**"写法。)

- [ ] **Step 3: 新增本片详细章节**

在 `docs/implementation-status.md` 的 "## M1-3 子阶段 B(第四片):ZONE 编辑工具" 章节末尾(`## 启动方式` 之前)插入新章节,内容按本文件已有的 CHANNEL/DOCK/FACILITY/ZONE 章节格式(范围 / 测试结果 / 交接契约),概述:锁冲突自动轮询(`LOCK_CONFLICT_RETRY_INTERVAL_MS=5000`)、online 事件立即重试、`describeLockStatus` 文案更新、双窗口/断网真实 e2e 验证结果,以及"`generation` 世代计数器保护新增的两条异步路径"这条复用的既有模式。

- [ ] **Step 4: Commit**

```bash
git add docs/implementation-status.md
git commit -m "docs(status): 记录 M1 子阶段 C 第一片(锁冲突/断网健壮性收尾)完成状态"
```

---

## Self-Review Notes(写计划时的自查,供执行者参考)

- **Spec 覆盖**:设计规格的"做"清单 4 项(轮询、online 重试、文案、e2e)分别对应 Task 1/2/3/(4+5);"不做"清单(撤销重做等独立切片、`REVISION_CONFLICT` 等既有分支不动、`"lost"` 状态不动、后端不动)在本计划里没有对应任务,符合预期。
- **类型一致性**:`LOCK_CONFLICT_RETRY_INTERVAL_MS` 在 Task 1 Step 3 定义、Step 1 测试和 Step 4 实现里引用的是同一个名字;`handleOnline`/`retryAcquireLock`/`scheduleConflictRetry` 三个新函数名在各步骤间保持一致,不存在改名不同步的情况。
- **執行顺序**:Task 1(轮询)与 Task 2(online 重试)相互独立,可以颠倒顺序执行;Task 3(文案)依赖 Task 1 引入的"conflict 期间会自动重试"这个事实才有意义,但代码层面不依赖 Task 1 的具体实现,可以并行;Task 4/5(e2e)依赖 Task 1-3 全部落地才能通过,必须放在最后;Task 6(文档)依赖 Task 1-5 的最终测试计数,必须放在最后。
