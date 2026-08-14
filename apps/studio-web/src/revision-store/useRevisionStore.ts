import { create } from "zustand";
import type { EditOperationInput } from "@hdmap/contracts";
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
let client: ApiClient | null = null;
let currentSessionId: string | null = null;
let networkErrorAttempt = 0;

export const useRevisionStore = create<RevisionStore>((set, get) => {
  function scheduleHeartbeat() {
    heartbeatScheduler.schedule(() => {
      void renewLock();
    }, LOCK_HEARTBEAT_INTERVAL_MS);
  }

  async function renewLock() {
    if (!client || !currentSessionId || get().lockState !== "held") {
      return;
    }
    try {
      const response = await acquireOrRenewLock(client, currentSessionId);
      set(withLockAcquired(get(), response));
      scheduleHeartbeat();
    } catch (error) {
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

  async function flush() {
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

    const operationIds = submittable.map((op) => op.operationId);
    set(withSaveStarted(get()));

    try {
      const response = await submitFeatureOperations(client, state.revisionId, state.lockToken, {
        expectedVersion: state.version,
        operations: submittable,
      });
      networkErrorAttempt = 0;
      set(withSaveSucceeded(get(), response, operationIds));
      if (selectSubmittableOperations(get()).length > 0) {
        scheduleFlush(SAVE_THROTTLE_MS);
      }
      return;
    } catch (error) {
      if (!(error instanceof ApiClientError)) {
        throw error;
      }
      await handleFlushError(error, state.revisionId, operationIds);
    }
  }

  async function handleFlushError(
    error: ApiClientError,
    revisionId: string,
    operationIds: string[],
  ) {
    if (error.code === "LOCK_CONFLICT") {
      if (!client || !currentSessionId) {
        return;
      }
      try {
        const lockResponse = await acquireOrRenewLock(client, currentSessionId);
        set(withLockAcquired(get(), lockResponse));
        scheduleFlush(SAVE_THROTTLE_MS);
      } catch {
        set(withLockLost(get(), "编辑锁已丢失,以下修改未保存"));
      }
      return;
    }

    if (error.code === "REVISION_CONFLICT") {
      if (!client) {
        return;
      }
      const [revision, features] = await Promise.all([
        getRevision(client, revisionId),
        listFeatures(client, revisionId),
      ]);
      set(withRevisionRefreshed(get(), revision, features));
      scheduleFlush(SAVE_THROTTLE_MS);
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
      client = new ApiClient({ token });
      currentSessionId = sessionId;
      networkErrorAttempt = 0;
      set(withAcquiring(get()));

      try {
        const lockResponse = await acquireOrRenewLock(client, sessionId);
        set(withLockAcquired(get(), lockResponse));
        scheduleHeartbeat();
        const features = await listFeatures(client, lockResponse.revisionId);
        set(withFeaturesLoaded(get(), features));
      } catch (error) {
        if (error instanceof ApiClientError) {
          set(withLockUnavailable(get(), describeApiError(error)));
          return;
        }
        throw error;
      }
    },

    teardown() {
      saveScheduler.cancel();
      heartbeatScheduler.cancel();
      const state = get();
      if (client && state.revisionId && state.lockToken && state.lockState === "held") {
        void releaseLock(client, state.revisionId, state.lockToken);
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
