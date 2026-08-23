import { useMemo } from "react";
import { create } from "zustand";
import type { EditOperationInput, SemanticFeature } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { ApiClientError, describeApiError } from "../api-client/errors.js";
import {
  acquireOrRenewLock,
  getRevision,
  listFeatures,
  releaseLock,
  submitFeatureOperations,
} from "../api-client/revisionApi.js";
import {
  initialRevisionState,
  selectEffectiveFeatures,
  selectSubmittableOperations,
  withAcquiring,
  withBatchBlocked,
  withFeaturesLoaded,
  withLockAcquired,
  withLockLost,
  withLockUnavailable,
  withOperationEnqueued,
  withRevisionRefreshed,
  withSaveNetworkError,
  withSaveStarted,
  withSaveSucceeded,
  type RevisionState,
} from "./revisionReducers.js";
import {
  createScheduler,
  LOCK_CONFLICT_RETRY_INTERVAL_MS,
  LOCK_HEARTBEAT_INTERVAL_MS,
  networkRetryDelay,
  SAVE_THROTTLE_MS,
} from "./scheduler.js";

export { selectEffectiveFeatures } from "./revisionReducers.js";
export type { LockState, PendingOperation, RevisionState, SaveStatus } from "./revisionReducers.js";

interface RevisionStoreActions {
  /** 会话页加载完成后调用一次:取锁 → 成功则加载已有对象列表 → 启动心跳续期。 */
  initialize: (sessionId: string, token: string) => Promise<void>;
  /** 离开会话 / 组件卸载:尽力而为释放锁,取消全部定时器,重置状态。 */
  teardown: () => void;
  enqueueOperation: (operation: EditOperationInput) => void;
}

export type RevisionStore = RevisionState & RevisionStoreActions;

// 模块级(非 React state)闭包:ApiClient 实例与当前 sessionId 只在 initialize/teardown
// 之间存在,定时器句柄同理——它们不是需要触发重渲染的数据,不属于 Zustand state。
const saveScheduler = createScheduler();
const heartbeatScheduler = createScheduler();
const conflictRetryScheduler = createScheduler();
let client: ApiClient | null = null;
let currentSessionId: string | null = null;
let networkErrorAttempt = 0;

/**
 * "世代"计数器:每次 initialize()/teardown() 都会推进它。saveScheduler/heartbeatScheduler 的
 * cancel() 只能取消"尚未触发"的定时器,取消不了已经发出、还在等待响应的网络请求
 * (acquireOrRenewLock/submitFeatureOperations/getRevision/listFeatures)。如果这些请求在
 * teardown() 之后才 resolve/reject,它们的延续(await 之后的代码)绝不能再往 Zustand state 里
 * 写东西,也绝不能再重新武装任何定时器——否则旧会话的残留数据或心跳会污染/复活到新会话里。
 * 每个可能跨 await 存活的函数在进入时记录 `const myGeneration = generation`,每次 await 之后、
 * 每次 set()/重新调度之前都检查 `generation === myGeneration`,不相等就直接放弃,当作这次调用
 * 从未发生过。
 */
let generation = 0;

export const useRevisionStore = create<RevisionStore>((set, get) => {
  function scheduleConflictRetry() {
    conflictRetryScheduler.schedule(() => {
      void retryAcquireLock();
    }, LOCK_CONFLICT_RETRY_INTERVAL_MS);
  }

  /**
   * initialize() 与 retryAcquireLock() 共用的"取锁 → 世代校验 → 写锁状态 → 启动心跳 →
   * 加载对象 → 世代校验 → 写对象状态"序列,连同取锁失败时 ApiClientError 分支的统一处理
   * (写 withLockUnavailable + 安排冲突重试)一并收敛到这里,避免两处逐字重复。
   *
   * 两个调用方对"非 ApiClientError 的未知异常"处理方式不同(initialize() 需要继续向上
   * 抛出给调用者;retryAcquireLock() 需要当成瞬时错误安排下一轮重试而不是让轮询停止)——
   * 这是它们唯一的行为差异,因此该分支不在这里处理,直接 rethrow,由各自的 catch 决定
   * 接下来做什么。
   *
   * 世代守卫语义与改造前逐点保持一致:每次 await 之后先检查 `generation === myGeneration`,
   * 不相等就直接放弃(不写 state、不重新武装定时器)——两处调用方在世代过期时都是"什么也
   * 不做",所以这里放弃时直接 return,不需要额外的哨兵值。
   */
  async function acquireLockAndLoadFeatures(
    activeClient: ApiClient,
    activeSessionId: string,
    myGeneration: number,
  ): Promise<void> {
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
      throw error;
    }
  }

  async function retryAcquireLock() {
    const myGeneration = generation;
    if (!client || !currentSessionId || get().lockState !== "conflict") {
      return;
    }
    const activeClient = client;
    const activeSessionId = currentSessionId;
    try {
      await acquireLockAndLoadFeatures(activeClient, activeSessionId, myGeneration);
    } catch {
      if (generation !== myGeneration) {
        return;
      }
      // 非 ApiClientError 的未知异常:和 renewLock() 的瞬时错误处理一致,按原间隔重试
      // 而不是让轮询永久停止。
      scheduleConflictRetry();
    }
  }

  function scheduleHeartbeat() {
    heartbeatScheduler.schedule(() => {
      void renewLock();
    }, LOCK_HEARTBEAT_INTERVAL_MS);
  }

  async function renewLock() {
    const myGeneration = generation;
    if (!client || !currentSessionId || get().lockState !== "held") {
      return;
    }
    const activeClient = client;
    const activeSessionId = currentSessionId;
    try {
      const response = await acquireOrRenewLock(activeClient, activeSessionId);
      // 等待期间 teardown()/新一轮 initialize() 已经发生:这次续期已经过期,
      // 不能覆盖新会话的状态,也不能重新武装心跳定时器。
      if (generation !== myGeneration) {
        return;
      }
      set(withLockAcquired(get(), response));
      scheduleHeartbeat();
    } catch (error) {
      if (generation !== myGeneration) {
        return;
      }
      if (
        error instanceof ApiClientError &&
        (error.code === "LOCK_CONFLICT" || error.code === "FORBIDDEN")
      ) {
        set(withLockLost(get(), "编辑锁已丢失,以下修改未保存"));
        return;
      }
      // 心跳请求本身的瞬时网络错误:不提前判定丢锁,按心跳间隔重试。
      scheduleHeartbeat();
    }
  }

  function scheduleFlush(delayMs: number) {
    saveScheduler.schedule(() => {
      void flush();
    }, delayMs);
  }

  /**
   * 浏览器 `online` 事件回调:网络恢复时,如果自动保存正卡在退避等待中且确实有
   * 待提交的操作,不必等下一个(可能长达数十秒的)指数退避间隔——取消已排队的
   * 定时器并立即重试一次。saveStatus 不是 retrying/error,或没有待提交操作时
   * 什么也不做,避免产生多余请求。
   */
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

  async function flush() {
    const myGeneration = generation;
    const state = get();
    if (
      !client ||
      state.lockState !== "held" ||
      !state.revisionId ||
      !state.lockToken ||
      state.version === null
    ) {
      return;
    }
    const submittable = selectSubmittableOperations(state);
    if (submittable.length === 0) {
      return;
    }

    const activeClient = client;
    const operationIds = submittable.map((op) => op.operationId);
    set(withSaveStarted(get()));

    try {
      const response = await submitFeatureOperations(
        activeClient,
        state.revisionId,
        state.lockToken,
        {
          expectedVersion: state.version,
          operations: submittable,
        },
      );
      // 等待期间当前会话已经被 teardown()/替换:这批提交结果已经跟当前 state 无关,
      // 直接丢弃,不写入、也不基于它安排下一轮节流。
      if (generation !== myGeneration) {
        return;
      }
      networkErrorAttempt = 0;
      set(withSaveSucceeded(get(), response, operationIds));
      if (selectSubmittableOperations(get()).length > 0) {
        scheduleFlush(SAVE_THROTTLE_MS);
      }
      return;
    } catch (error) {
      if (generation !== myGeneration) {
        return;
      }
      if (!(error instanceof ApiClientError)) {
        // 非 ApiClientError 的未知异常:flush() 是被 scheduleFlush 里的 `void flush()`
        // 方式调用的,这里如果 throw 会变成未处理的 Promise 拒绝,且自动保存会卡死。
        // 统一按网络错误的退避路径处理,保证自动保存最终会自行恢复。
        networkErrorAttempt += 1;
        set(withSaveNetworkError(get(), "发生未知错误,正在重试"));
        scheduleFlush(networkRetryDelay(networkErrorAttempt));
        return;
      }
      await handleFlushError(error, state.revisionId, operationIds, myGeneration);
    }
  }

  async function handleFlushError(
    error: ApiClientError,
    revisionId: string,
    operationIds: string[],
    myGeneration: number,
  ) {
    if (error.code === "LOCK_CONFLICT") {
      if (!client || !currentSessionId) {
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
        scheduleFlush(SAVE_THROTTLE_MS);
      } catch {
        if (generation !== myGeneration) {
          return;
        }
        set(withLockLost(get(), "编辑锁已丢失,以下修改未保存"));
      }
      return;
    }

    if (error.code === "REVISION_CONFLICT") {
      if (!client) {
        return;
      }
      const activeClient = client;
      try {
        const [revision, features] = await Promise.all([
          getRevision(activeClient, revisionId),
          listFeatures(activeClient, revisionId),
        ]);
        if (generation !== myGeneration) {
          return;
        }
        set(withRevisionRefreshed(get(), revision, features));
        scheduleFlush(SAVE_THROTTLE_MS);
      } catch (refreshError) {
        if (generation !== myGeneration) {
          return;
        }
        // 版本冲突之后紧跟着网络抖动是完全现实的组合:getRevision/listFeatures
        // 任一失败都不能让异常穿透——按网络错误的指数退避路径处理,而不是让
        // saveStatus 卡在 "saving" 且产生未处理的 Promise 拒绝。
        const message =
          refreshError instanceof ApiClientError
            ? describeApiError(refreshError)
            : "发生未知错误,正在重试";
        networkErrorAttempt += 1;
        set(withSaveNetworkError(get(), message));
        scheduleFlush(networkRetryDelay(networkErrorAttempt));
      }
      return;
    }

    if (error.code === "FEATURE_VALIDATION_ERROR" || error.code === "FEATURE_CONFLICT") {
      set(withBatchBlocked(get(), operationIds, describeApiError(error)));
      return;
    }

    // NETWORK_ERROR 及其它未特殊处理的错误码:指数退避后重试整批。
    networkErrorAttempt += 1;
    set(withSaveNetworkError(get(), describeApiError(error)));
    scheduleFlush(networkRetryDelay(networkErrorAttempt));
  }

  return {
    ...initialRevisionState,

    async initialize(sessionId, token) {
      // 每次 initialize() 都推进世代:即使调用方忘了先 teardown() 就连续 initialize()
      // 两次,前一次调用的延续也会因为世代不匹配而作废,不会污染这一次的状态。
      const myGeneration = (generation += 1);
      client = new ApiClient({ token });
      currentSessionId = sessionId;
      networkErrorAttempt = 0;
      set(withAcquiring(get()));
      window.addEventListener("online", handleOnline);

      await acquireLockAndLoadFeatures(client, sessionId, myGeneration);
    },

    teardown() {
      // 推进世代,让所有仍在等待网络响应的旧调用(initialize/flush/renewLock 的延续)
      // 在 await 后自行发现"我已经过期"并放弃,不再写 state、不再重新武装定时器。
      generation += 1;
      saveScheduler.cancel();
      heartbeatScheduler.cancel();
      conflictRetryScheduler.cancel();
      window.removeEventListener("online", handleOnline);
      const state = get();
      if (client && state.revisionId && state.lockToken && state.lockState === "held") {
        // 卸载时释放锁是尽力而为的操作,失败(网络抖动等)不需要用户感知,也不能变成
        // 未处理的 Promise 拒绝——用 .catch(() => {}) 显式吞掉,而不是 `void` 静默忽略。
        releaseLock(client, state.revisionId, state.lockToken).catch(() => {});
      }
      client = null;
      currentSessionId = null;
      networkErrorAttempt = 0;
      set(initialRevisionState);
    },

    enqueueOperation(operation) {
      set(withOperationEnqueued(get(), operation));
      scheduleFlush(SAVE_THROTTLE_MS);
    },
  };
});

/**
 * selectEffectiveFeatures 每次调用都会为受 pendingOperations 影响的对象新建对象
 * 字面量(即使字段值没变,引用也不同),如果把它整个当 Zustand 选择器直接订阅,
 * 每次渲染都会产生"看起来变了"的新数组,导致无限重渲染(React 报 "Maximum update
 * depth exceeded")。这里只订阅真正会变的原始字段(features/pendingOperations/
 * revisionId,三者在 revisionReducers 里没被触碰时都保持同一引用),用 useMemo
 * 收敛到这三者的引用不变时不重新计算,从根源上避免这个问题,而不是靠浅比较兜底。
 * 与 FeatureInspectorPanel.tsx 里的内联实现等价,提取成 hook 供 SceneCanvas.tsx 复用。
 */
export function useEffectiveFeatures(): SemanticFeature[] {
  const features = useRevisionStore((state) => state.features);
  const pendingOperations = useRevisionStore((state) => state.pendingOperations);
  const revisionId = useRevisionStore((state) => state.revisionId);
  return useMemo(
    () => selectEffectiveFeatures({ features, pendingOperations, revisionId }),
    [features, pendingOperations, revisionId],
  );
}
