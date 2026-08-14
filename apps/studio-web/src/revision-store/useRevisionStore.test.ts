import { act } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AcquireLockResponse, SemanticFeature } from "@hdmap/contracts";
import { ApiClientError } from "../api-client/errors.js";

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
});
