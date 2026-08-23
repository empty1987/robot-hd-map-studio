import { act } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type {
  AcquireLockResponse,
  SemanticFeature,
  SubmitOperationsResponse,
} from "@hdmap/contracts";
import { ApiClientError } from "../api-client/errors.js";
import {
  LOCK_CONFLICT_RETRY_INTERVAL_MS,
  LOCK_HEARTBEAT_INTERVAL_MS,
  networkRetryDelay,
} from "./scheduler.js";

const acquireOrRenewLock = vi.fn();
const releaseLock = vi.fn();
const submitFeatureOperations = vi.fn();
const getRevision = vi.fn();
const listFeatures = vi.fn();

// vi.mock 调用会被 Vitest 提升到文件顶部(所有 import 之前执行),所以下面的
// 静态 import "./useRevisionStore.js" 拿到的已经是 mock 过 revisionApi 依赖之后的模块。
vi.mock("../api-client/revisionApi.js", () => ({
  acquireOrRenewLock: (...args: unknown[]) => acquireOrRenewLock(...args),
  releaseLock: (...args: unknown[]) => releaseLock(...args),
  submitFeatureOperations: (...args: unknown[]) => submitFeatureOperations(...args),
  getRevision: (...args: unknown[]) => getRevision(...args),
  listFeatures: (...args: unknown[]) => listFeatures(...args),
}));

import { useRevisionStore } from "./useRevisionStore.js";

const lockResponse: AcquireLockResponse = {
  revisionId: "rev-1",
  lockToken: "lock-1",
  expiresAt: "2026-08-15T00:00:45Z",
  version: 0,
};

function createOp(id: string) {
  return {
    operationId: id,
    type: "CREATE_FEATURE" as const,
    payload: {
      featureId: `f-${id}`,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 },
    },
  };
}

describe("useRevisionStore", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    acquireOrRenewLock.mockReset();
    releaseLock.mockReset();
    submitFeatureOperations.mockReset();
    getRevision.mockReset();
    listFeatures.mockReset();
    listFeatures.mockResolvedValue([]);
    // teardown() 现在对 releaseLock(...) 的返回值调用 .catch(...)(问题 3 修复:
    // 用显式 .catch(() => {}) 替代 `void`,避免真实网络错误产生未处理的 Promise 拒绝)。
    // 给它一个默认的已解决 Promise,这样下面这行(以及每个测试用例开始前隐式清理
    // 上一个测试残留状态)都不会因为 mockReset() 后返回 undefined 而在 .catch 上抛出。
    releaseLock.mockResolvedValue(undefined);
    useRevisionStore.getState().teardown();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("initialize acquires the lock and loads existing features on success", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    const feature = { id: "f0" } as SemanticFeature;
    listFeatures.mockResolvedValue([feature]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    expect(useRevisionStore.getState().lockState).toBe("held");
    expect(useRevisionStore.getState().revisionId).toBe("rev-1");
    expect(useRevisionStore.getState().features).toEqual([feature]);
  });

  it("initialize degrades to conflict lockState when the lock is unavailable", async () => {
    acquireOrRenewLock.mockRejectedValue(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    expect(useRevisionStore.getState().lockState).toBe("conflict");
    expect(listFeatures).not.toHaveBeenCalled();
  });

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

  it("enqueueOperation schedules a flush that submits after the throttle delay", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockResolvedValue({ version: 1, appliedCount: 1 });
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });
    expect(submitFeatureOperations).not.toHaveBeenCalled();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(submitFeatureOperations).toHaveBeenCalledWith(
      expect.anything(),
      "rev-1",
      "lock-1",
      { expectedVersion: 0, operations: [createOp("op-1")] },
    );
    // 注意:这里用 vi.waitFor(而不是 @testing-library/react 的 waitFor)——后者用
    // (被 fake timers 接管的)全局 setInterval 轮询,vi.advanceTimersByTimeAsync
    // 返回后不会再有任何东西推进这个轮询定时器,导致真实挂起直到 wall-clock 测试超时。
    // vi.waitFor 内部用 getSafeTimers() 拿到未被 mock 的真实定时器做轮询壳,并在每次
    // 轮询时主动 vi.advanceTimersByTime(interval),因此与 fake timers 天然兼容。
    await vi.waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(1);
  });

  it("on REVISION_CONFLICT, refreshes version/features and keeps the same operationId for retry", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockRejectedValueOnce(
      new ApiClientError({ code: "REVISION_CONFLICT", message: "冲突", status: 409, traceId: null }),
    );
    getRevision.mockResolvedValue({ id: "rev-1", sessionId: "session-1", version: 5 });
    listFeatures.mockResolvedValue([]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(useRevisionStore.getState().version).toBe(5);
    expect(useRevisionStore.getState().pendingOperations.map((p) => p.operation.operationId)).toEqual([
      "op-1",
    ]);
  });

  // 回归测试(问题 3):REVISION_CONFLICT 恢复路径里 getRevision/listFeatures 紧接着
  // 遇到网络抖动,不能让 saveStatus 卡在 "saving"、也不能产生未处理的 Promise 拒绝——
  // 应该退化为跟 NETWORK_ERROR 一致的指数退避重试,并最终自行恢复。
  it("on REVISION_CONFLICT followed by a network error while refreshing, falls back to retrying instead of getting stuck on saving", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations
      .mockRejectedValueOnce(
        new ApiClientError({ code: "REVISION_CONFLICT", message: "冲突", status: 409, traceId: null }),
      )
      .mockResolvedValueOnce({ version: 6, appliedCount: 1 });
    getRevision.mockRejectedValueOnce(
      new ApiClientError({ code: "NETWORK_ERROR", message: "网络连接失败", status: null, traceId: null }),
    );
    listFeatures.mockResolvedValue([]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    // 首次提交收到 REVISION_CONFLICT,内部 getRevision 又失败于网络错误。
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(useRevisionStore.getState().saveStatus).toBe("retrying");
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);

    // 按指数退避重新调度后的一轮:提交成功。
    await act(async () => {
      await vi.advanceTimersByTimeAsync(networkRetryDelay(1));
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(2);
    await vi.waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(6);
  });

  it("on FEATURE_VALIDATION_ERROR, blocks the submitted batch and stops auto-retry", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockRejectedValue(
      new ApiClientError({
        code: "FEATURE_VALIDATION_ERROR",
        message: "缺少必填属性",
        status: 400,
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

    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);
    expect(useRevisionStore.getState().pendingOperations[0]?.blocked).toBe(true);

    // 再往前推进,不应该有新的提交(blocked 操作不参与自动重试)。
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);
  });

  it("teardown releases the lock and cancels pending timers", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    releaseLock.mockResolvedValue(undefined);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    act(() => {
      useRevisionStore.getState().teardown();
    });

    expect(releaseLock).toHaveBeenCalledWith(expect.anything(), "rev-1", "lock-1");
    expect(useRevisionStore.getState().lockState).toBe("idle");
  });

  // ---------------------------------------------------------------------
  // 修复问题 1:过期的异步延续不能在 teardown() 之后污染新会话的状态,
  // 也不能重新武装已经被取消的定时器。
  // ---------------------------------------------------------------------

  it("discards a stale in-flight initialize() after teardown() + re-initialize() for a different session", async () => {
    // 用手动可控的 Promise 模拟"旧会话"的取锁请求迟迟未返回。
    let resolveOldLock!: (value: AcquireLockResponse) => void;
    const oldLockPromise = new Promise<AcquireLockResponse>((resolve) => {
      resolveOldLock = resolve;
    });
    acquireOrRenewLock.mockReturnValueOnce(oldLockPromise);

    // 故意不 await:initialize("session-old", ...) 卡在 acquireOrRenewLock 里未 resolve。
    const oldInitPromise = useRevisionStore.getState().initialize("session-old", "token-old");

    // 旧请求还没返回,调用方就已经 teardown() 并为一个不同的 session 重新 initialize()。
    act(() => {
      useRevisionStore.getState().teardown();
    });

    const newLockResponse: AcquireLockResponse = {
      revisionId: "rev-new",
      lockToken: "lock-new",
      expiresAt: "2026-08-15T00:01:00Z",
      version: 9,
    };
    const newFeature = { id: "f-new" } as SemanticFeature;
    acquireOrRenewLock.mockResolvedValueOnce(newLockResponse);
    listFeatures.mockResolvedValueOnce([newFeature]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-new", "token-new");
    });

    expect(useRevisionStore.getState().revisionId).toBe("rev-new");
    expect(useRevisionStore.getState().features).toEqual([newFeature]);

    // 现在才让"旧"取锁请求 resolve —— 不应该覆盖新 session 刚刚设好的状态。
    const oldLockResponse: AcquireLockResponse = {
      revisionId: "rev-old",
      lockToken: "lock-old",
      expiresAt: "2026-08-15T00:00:30Z",
      version: 0,
    };
    await act(async () => {
      resolveOldLock(oldLockResponse);
      await oldInitPromise;
    });

    expect(useRevisionStore.getState().revisionId).toBe("rev-new");
    expect(useRevisionStore.getState().lockToken).toBe("lock-new");
    expect(useRevisionStore.getState().features).toEqual([newFeature]);
    // 旧调用应该在检测到"世代"不匹配后立刻放弃,不应该继续往下调用 listFeatures。
    expect(listFeatures).toHaveBeenCalledTimes(1);
  });

  it("discards a stale in-flight heartbeat renewal after teardown() and does not re-arm the heartbeat scheduler", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse);
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    // 心跳定时器触发,renewLock() 卡在 acquireOrRenewLock 里未 resolve。
    let resolveRenewal!: (value: AcquireLockResponse) => void;
    const renewalPromise = new Promise<AcquireLockResponse>((resolve) => {
      resolveRenewal = resolve;
    });
    acquireOrRenewLock.mockReturnValueOnce(renewalPromise);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_HEARTBEAT_INTERVAL_MS);
    });
    expect(acquireOrRenewLock).toHaveBeenCalledTimes(2);

    // 续期请求还没返回,调用方就已经 teardown()。
    act(() => {
      useRevisionStore.getState().teardown();
    });
    expect(useRevisionStore.getState().lockState).toBe("idle");

    // 这才让续期请求 resolve —— 不应该把 lockState 拉回 "held"。
    const staleRenewal: AcquireLockResponse = { ...lockResponse, expiresAt: "2026-08-15T00:09:00Z" };
    await act(async () => {
      resolveRenewal(staleRenewal);
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(useRevisionStore.getState().lockState).toBe("idle");

    // 如果这次过期的续期错误地重新武装了心跳定时器,这里再推进一个心跳间隔就会
    // 看到额外的调用;修复后不应该再有任何调用。
    acquireOrRenewLock.mockClear();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_HEARTBEAT_INTERVAL_MS);
    });
    expect(acquireOrRenewLock).not.toHaveBeenCalled();
  });

  it("discards a stale in-flight submit after teardown() + re-initialize() for a different session", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse);
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    // 提交请求卡住未 resolve。
    let resolveSubmit!: (value: SubmitOperationsResponse) => void;
    const submitPromise = new Promise<SubmitOperationsResponse>((resolve) => {
      resolveSubmit = resolve;
    });
    submitFeatureOperations.mockReturnValueOnce(submitPromise);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);

    // 提交还没返回,调用方就已经 teardown() 并为一个不同的 session 重新 initialize()。
    act(() => {
      useRevisionStore.getState().teardown();
    });

    const newLockResponse: AcquireLockResponse = {
      revisionId: "rev-new",
      lockToken: "lock-new",
      expiresAt: "2026-08-15T00:01:00Z",
      version: 9,
    };
    acquireOrRenewLock.mockResolvedValueOnce(newLockResponse);
    await act(async () => {
      await useRevisionStore.getState().initialize("session-new", "token-new");
    });
    expect(useRevisionStore.getState().version).toBe(9);

    // 旧提交这才成功返回 —— 不应该覆盖新 session 的 version。
    await act(async () => {
      resolveSubmit({ version: 1, appliedCount: 1 });
      await Promise.resolve();
      await Promise.resolve();
    });

    expect(useRevisionStore.getState().revisionId).toBe("rev-new");
    expect(useRevisionStore.getState().version).toBe(9);
  });

  // ---------------------------------------------------------------------
  // 修复问题 2:补齐 LOCK_CONFLICT 重取锁成功/失败、NETWORK_ERROR 指数退避、
  // 心跳续期成功/失败的测试覆盖。
  // ---------------------------------------------------------------------

  it("on submit LOCK_CONFLICT, re-acquires the lock and resubmits with the new token", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse); // initialize()
    submitFeatureOperations.mockRejectedValueOnce(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );
    const renewedLock: AcquireLockResponse = {
      revisionId: "rev-1",
      lockToken: "lock-2",
      expiresAt: "2026-08-15T00:01:00Z",
      version: 0,
    };
    acquireOrRenewLock.mockResolvedValueOnce(renewedLock); // 提交时被抢锁后的重新取锁
    submitFeatureOperations.mockResolvedValueOnce({ version: 1, appliedCount: 1 }); // 用新 token 重新提交

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    await act(async () => {
      // 首次提交收到 LOCK_CONFLICT,内部重新取锁成功后再次 scheduleFlush(5000)。
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(useRevisionStore.getState().lockToken).toBe("lock-2");

    await act(async () => {
      // 用新 token 重新提交。
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(submitFeatureOperations).toHaveBeenNthCalledWith(2, expect.anything(), "rev-1", "lock-2", {
      expectedVersion: 0,
      operations: [createOp("op-1")],
    });
    await vi.waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(1);
  });

  it("on submit LOCK_CONFLICT, degrades to lost state when re-acquiring the lock also fails", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse); // initialize()
    submitFeatureOperations.mockRejectedValue(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );
    acquireOrRenewLock.mockRejectedValueOnce(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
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

    expect(useRevisionStore.getState().lockState).toBe("lost");
    expect(useRevisionStore.getState().lockToken).toBeNull();
  });

  it("on NETWORK_ERROR, retries the batch with exponential backoff until it succeeds", async () => {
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
      await vi.advanceTimersByTimeAsync(5000); // 首次提交,失败 → 第 1 次网络错误退避
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);
    expect(useRevisionStore.getState().saveStatus).toBe("retrying");

    await act(async () => {
      await vi.advanceTimersByTimeAsync(networkRetryDelay(1)); // 第 2 次提交,仍失败 → 第 2 次退避
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(2);
    // 验证退避延迟真的在变化(而不是固定间隔):第 2 次的延迟比第 1 次更长。
    expect(networkRetryDelay(2)).toBeGreaterThan(networkRetryDelay(1));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(networkRetryDelay(2)); // 第 3 次提交,成功
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(3);
    await vi.waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(1);
  });

  it("renews the lock on the heartbeat interval and updates expiresAt", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse); // initialize()
    const renewed: AcquireLockResponse = { ...lockResponse, expiresAt: "2026-08-15T00:01:00Z" };
    acquireOrRenewLock.mockResolvedValueOnce(renewed); // 心跳续期

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_HEARTBEAT_INTERVAL_MS);
    });

    expect(acquireOrRenewLock).toHaveBeenCalledTimes(2);
    expect(acquireOrRenewLock).toHaveBeenNthCalledWith(2, expect.anything(), "session-1");
    expect(useRevisionStore.getState().expiresAt).toBe("2026-08-15T00:01:00Z");
    expect(useRevisionStore.getState().lockState).toBe("held");
  });

  it("on heartbeat LOCK_CONFLICT, degrades to lost state", async () => {
    acquireOrRenewLock.mockResolvedValueOnce(lockResponse); // initialize()
    acquireOrRenewLock.mockRejectedValueOnce(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LOCK_HEARTBEAT_INTERVAL_MS);
    });

    expect(useRevisionStore.getState().lockState).toBe("lost");
    expect(useRevisionStore.getState().lockToken).toBeNull();
  });
});
