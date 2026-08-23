import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SemanticFeature,
  SubmitOperationsResponse,
} from "@hdmap/contracts";

export type LockState = "idle" | "acquiring" | "held" | "conflict" | "lost";
export type SaveStatus = "idle" | "saving" | "saved" | "retrying" | "error";

export interface PendingOperation {
  operation: EditOperationInput;
  /** FEATURE_VALIDATION_ERROR / FEATURE_CONFLICT 命中后置 true,退出自动提交队列
   *  (仍保留在数组里,供 feature-inspector 定位错误信息)。 */
  blocked: boolean;
  errorMessage: string | null;
}

export interface RevisionState {
  lockState: LockState;
  lockMessage: string | null;
  revisionId: string | null;
  version: number | null;
  lockToken: string | null;
  expiresAt: string | null;
  pendingOperations: PendingOperation[];
  /** 服务端已确认的对象列表(GET .../features 的结果);不含尚未提交成功的本地草稿对象。 */
  features: SemanticFeature[];
  saveStatus: SaveStatus;
  saveMessage: string | null;
}

export const initialRevisionState: RevisionState = {
  lockState: "idle",
  lockMessage: null,
  revisionId: null,
  version: null,
  lockToken: null,
  expiresAt: null,
  pendingOperations: [],
  features: [],
  saveStatus: "idle",
  saveMessage: null,
};

export function withAcquiring(state: RevisionState): RevisionState {
  return { ...state, lockState: "acquiring", lockMessage: null };
}

export function withLockAcquired(
  state: RevisionState,
  response: AcquireLockResponse,
): RevisionState {
  return {
    ...state,
    lockState: "held",
    lockMessage: null,
    revisionId: response.revisionId,
    version: response.version,
    lockToken: response.lockToken,
    expiresAt: response.expiresAt,
  };
}

/** 锁被他人占用(LOCK_CONFLICT)或当前角色无编辑权限(FORBIDDEN),效果一致:降级只读。 */
export function withLockUnavailable(state: RevisionState, message: string): RevisionState {
  return { ...state, lockState: "conflict", lockMessage: message, lockToken: null };
}

/** 已持有锁后被抢占(心跳续期或提交时收到 LOCK_CONFLICT 且重新取锁失败)。 */
export function withLockLost(state: RevisionState, message: string): RevisionState {
  return { ...state, lockState: "lost", lockMessage: message, lockToken: null };
}

export function withFeaturesLoaded(
  state: RevisionState,
  features: SemanticFeature[],
): RevisionState {
  return { ...state, features };
}

export function withOperationEnqueued(
  state: RevisionState,
  operation: EditOperationInput,
): RevisionState {
  return {
    ...state,
    pendingOperations: [
      ...state.pendingOperations,
      { operation, blocked: false, errorMessage: null },
    ],
  };
}

export function withSaveStarted(state: RevisionState): RevisionState {
  return { ...state, saveStatus: "saving", saveMessage: null };
}

/**
 * 提交成功:被本批提交的操作从队列移出,version 前进,并把这些操作"烘焙"进
 * state.features(服务端已确认列表)。不烘焙的话,操作一旦从 pendingOperations
 * 移出,selectEffectiveFeatures 就既读不到它(不再是 pending)也读不到它(还没被
 * 写进 features,features 只在 initialize()/REVISION_CONFLICT 时才刷新)——
 * 保存成功的瞬间对象会从场景里消失,直到下次整页刷新才重新出现。
 */
export function withSaveSucceeded(
  state: RevisionState,
  response: SubmitOperationsResponse,
  submittedOperationIds: readonly string[],
): RevisionState {
  const submitted = new Set(submittedOperationIds);
  const byId = new Map(state.features.map((f) => [f.id, f]));
  for (const { operation } of state.pendingOperations) {
    if (submitted.has(operation.operationId)) {
      applyFeatureOperation(byId, operation, state.revisionId);
    }
  }
  return {
    ...state,
    version: response.version,
    features: [...byId.values()],
    pendingOperations: state.pendingOperations.filter(
      (p) => !submitted.has(p.operation.operationId),
    ),
    saveStatus: "saved",
    saveMessage: null,
  };
}

export function withSaveNetworkError(state: RevisionState, message: string): RevisionState {
  return { ...state, saveStatus: "retrying", saveMessage: message };
}

/**
 * REVISION_CONFLICT:刷新本地 version 与服务端对象列表;pendingOperations 原样保留
 * (operationId 不变)以便下一轮节流重放——这就是规格里说的"rebase"的全部含义,
 * 不需要对操作本身做任何坐标/属性变换。
 */
export function withRevisionRefreshed(
  state: RevisionState,
  revision: MapRevision,
  features: SemanticFeature[],
): RevisionState {
  return {
    ...state,
    version: revision.version,
    features,
    saveStatus: "retrying",
    saveMessage: "草稿版本已更新,正在重新提交",
  };
}

/**
 * FEATURE_VALIDATION_ERROR / FEATURE_CONFLICT:批次提交是整批原子的,后端不会告诉
 * 前端具体哪个 operationId 出错,所以把"本次提交的整批"标记为 blocked——见本文件
 * Global Constraints 里对这个简化的说明。
 */
export function withBatchBlocked(
  state: RevisionState,
  submittedOperationIds: readonly string[],
  errorMessage: string,
): RevisionState {
  const blockedIds = new Set(submittedOperationIds);
  return {
    ...state,
    pendingOperations: state.pendingOperations.map((p) =>
      blockedIds.has(p.operation.operationId) ? { ...p, blocked: true, errorMessage } : p,
    ),
    saveStatus: "error",
    saveMessage: errorMessage,
  };
}

/** 只有未 blocked 的操作参与下一轮自动提交。 */
export function selectSubmittableOperations(state: RevisionState): EditOperationInput[] {
  return state.pendingOperations.filter((p) => !p.blocked).map((p) => p.operation);
}

interface WaypointCreateOrUpdatePayload {
  featureId: string;
  featureType?: string;
  geometry: SemanticFeature["geometry"];
  properties: SemanticFeature["properties"];
}

interface DeleteFeaturePayload {
  featureId: string;
}

/**
 * 把一条 CREATE_FEATURE/UPDATE_FEATURE/DELETE_FEATURE 操作应用到 id→对象 的 Map 上
 * (原地修改 byId)。selectEffectiveFeatures(合并全部 pendingOperations 做乐观渲染)
 * 和 withSaveSucceeded(把已保存的操作烘焙进 features)共用同一份"操作怎么改对象"
 * 的逻辑,避免两处各写一遍、后续容易失配。
 */
function applyFeatureOperation(
  byId: Map<string, SemanticFeature>,
  operation: EditOperationInput,
  revisionId: string | null,
): void {
  if (operation.type === "CREATE_FEATURE" || operation.type === "UPDATE_FEATURE") {
    const payload = operation.payload as unknown as WaypointCreateOrUpdatePayload;
    const existing = byId.get(payload.featureId);
    byId.set(payload.featureId, {
      id: payload.featureId,
      revisionId: revisionId ?? "",
      featureType: payload.featureType ?? existing?.featureType ?? "WAYPOINT",
      geometry: payload.geometry,
      properties: payload.properties,
      createdAt: existing?.createdAt ?? new Date(0).toISOString(),
      updatedAt: existing?.updatedAt ?? new Date(0).toISOString(),
    });
  } else if (operation.type === "DELETE_FEATURE") {
    const payload = operation.payload as unknown as DeleteFeaturePayload;
    byId.delete(payload.featureId);
  }
}

/**
 * 把"服务端已确认对象" + "本地未提交的 pendingOperations"合并成场景渲染应该展示的
 * 有效对象列表:CREATE_FEATURE/UPDATE_FEATURE 覆盖同 id 的服务端对象(乐观渲染),
 * DELETE_FEATURE 隐藏对应对象。子阶段 A 只有 WAYPOINT 一种类型,足够处理全部三种
 * 操作类型;子阶段 B 新增对象类型时这个合并逻辑不需要改变。
 */
export function selectEffectiveFeatures(
  state: Pick<RevisionState, "features" | "pendingOperations" | "revisionId">,
): SemanticFeature[] {
  const byId = new Map(state.features.map((f) => [f.id, f]));
  for (const { operation } of state.pendingOperations) {
    applyFeatureOperation(byId, operation, state.revisionId);
  }
  return [...byId.values()];
}
