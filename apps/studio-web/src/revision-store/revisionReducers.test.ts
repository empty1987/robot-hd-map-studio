import { describe, expect, it } from "vitest";
import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SemanticFeature,
  SubmitOperationsResponse,
} from "@hdmap/contracts";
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
} from "./revisionReducers.js";

const lockResponse: AcquireLockResponse = {
  revisionId: "rev-1",
  lockToken: "lock-1",
  expiresAt: "2026-08-15T00:00:45Z",
  version: 0,
};

function createOp(operationId: string, featureId: string): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 },
    },
  };
}

describe("revisionReducers", () => {
  it("withAcquiring sets lockState to acquiring and clears any prior message", () => {
    const state = withAcquiring({ ...initialRevisionState, lockMessage: "旧消息" });
    expect(state.lockState).toBe("acquiring");
    expect(state.lockMessage).toBeNull();
  });

  it("withLockAcquired stores revisionId/version/lockToken/expiresAt and sets lockState=held", () => {
    const state = withLockAcquired(initialRevisionState, lockResponse);
    expect(state.lockState).toBe("held");
    expect(state.revisionId).toBe("rev-1");
    expect(state.version).toBe(0);
    expect(state.lockToken).toBe("lock-1");
    expect(state.expiresAt).toBe("2026-08-15T00:00:45Z");
  });

  it("withLockUnavailable degrades to conflict state without a token", () => {
    const held = withLockAcquired(initialRevisionState, lockResponse);
    const state = withLockUnavailable(held, "编辑锁被占用");
    expect(state.lockState).toBe("conflict");
    expect(state.lockMessage).toBe("编辑锁被占用");
    expect(state.lockToken).toBeNull();
  });

  it("withLockLost clears the token and sets lockState=lost", () => {
    const held = withLockAcquired(initialRevisionState, lockResponse);
    const state = withLockLost(held, "编辑锁已丢失");
    expect(state.lockState).toBe("lost");
    expect(state.lockToken).toBeNull();
  });

  it("withFeaturesLoaded replaces the server-confirmed feature list", () => {
    const feature = { id: "f1" } as SemanticFeature;
    const state = withFeaturesLoaded(initialRevisionState, [feature]);
    expect(state.features).toEqual([feature]);
  });

  it("withOperationEnqueued appends an unblocked pending operation", () => {
    const op = createOp("op-1", "f1");
    const state = withOperationEnqueued(initialRevisionState, op);
    expect(state.pendingOperations).toEqual([{ operation: op, blocked: false, errorMessage: null }]);
  });

  it("selectSubmittableOperations excludes blocked operations", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const state = withBatchBlocked(
      withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2),
      ["op-1"],
      "校验失败",
    );
    expect(selectSubmittableOperations(state)).toEqual([op2]);
  });

  it("withSaveSucceeded removes submitted operations and advances version", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.pendingOperations).toEqual([]);
    expect(state.version).toBe(1);
    expect(state.saveStatus).toBe("saved");
  });

  it("withSaveSucceeded keeps operations outside the submitted batch", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const enqueued = withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2);
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.pendingOperations.map((p) => p.operation.operationId)).toEqual(["op-2"]);
  });

  it("withSaveSucceeded merges the saved CREATE_FEATURE into features, so it stays visible after pendingOperations is cleared", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued({ ...initialRevisionState, revisionId: "rev-1" }, op);
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.pendingOperations).toEqual([]);
    expect(state.features.map((f) => f.id)).toEqual(["f1"]);
    expect(selectEffectiveFeatures(state).map((f) => f.id)).toEqual(["f1"]);
  });

  it("withSaveSucceeded merges a saved UPDATE_FEATURE onto the existing server feature", () => {
    const existing = {
      id: "f1",
      revisionId: "rev-1",
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [0, 0, 0] },
      properties: { taskType: "PATROL_POINT", label: "old-label", headingDeg: 0 },
      createdAt: "2026-01-01T00:00:00Z",
      updatedAt: "2026-01-01T00:00:00Z",
    } as SemanticFeature;
    const loaded = withFeaturesLoaded({ ...initialRevisionState, revisionId: "rev-1" }, [existing]);
    const updateOp: EditOperationInput = {
      operationId: "op-2",
      type: "UPDATE_FEATURE",
      payload: {
        featureId: "f1",
        geometry: { type: "Point", coordinates: [9, 9, 0] },
        properties: { taskType: "PATROL_POINT", label: "new-label", headingDeg: 180 },
      },
    };
    const enqueued = withOperationEnqueued(loaded, updateOp);
    const response: SubmitOperationsResponse = { version: 2, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-2"]);

    expect(state.features).toHaveLength(1);
    expect(state.features[0]?.properties).toEqual({
      taskType: "PATROL_POINT",
      label: "new-label",
      headingDeg: 180,
    });
    // 保留原始 createdAt,只有 UPDATE 覆盖的字段变化——不是整条记录被替换成占位值。
    expect(state.features[0]?.createdAt).toBe("2026-01-01T00:00:00Z");
  });

  it("withSaveSucceeded removes a saved DELETE_FEATURE from features", () => {
    const existing = { id: "f1", revisionId: "rev-1" } as SemanticFeature;
    const loaded = withFeaturesLoaded({ ...initialRevisionState, revisionId: "rev-1" }, [existing]);
    const deleteOp: EditOperationInput = {
      operationId: "op-3",
      type: "DELETE_FEATURE",
      payload: { featureId: "f1" },
    };
    const enqueued = withOperationEnqueued(loaded, deleteOp);
    const response: SubmitOperationsResponse = { version: 2, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-3"]);

    expect(state.features).toEqual([]);
  });

  it("withSaveSucceeded does not apply operations outside the submitted batch to features", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const enqueued = withOperationEnqueued(
      withOperationEnqueued({ ...initialRevisionState, revisionId: "rev-1" }, op1),
      op2,
    );
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.features.map((f) => f.id)).toEqual(["f1"]);
    expect(state.pendingOperations.map((p) => p.operation.operationId)).toEqual(["op-2"]);
    // 还没保存的 op-2 依然只通过 pendingOperations 合并可见,不应该被塞进 features。
    expect(selectEffectiveFeatures(state).map((f) => f.id).sort()).toEqual(["f1", "f2"]);
  });

  it("withSaveNetworkError sets saveStatus=retrying and keeps pendingOperations untouched", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);

    const state = withSaveNetworkError(enqueued, "网络中断");

    expect(state.saveStatus).toBe("retrying");
    expect(state.pendingOperations).toHaveLength(1);
  });

  it("withRevisionRefreshed updates version/features but keeps pendingOperations' operationId unchanged (rebase)", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);
    const revision = { id: "rev-1", sessionId: "s1", version: 3 } as MapRevision;
    const features = [{ id: "f0" } as SemanticFeature];

    const state = withRevisionRefreshed(enqueued, revision, features);

    expect(state.version).toBe(3);
    expect(state.features).toEqual(features);
    expect(state.pendingOperations.map((p) => p.operation.operationId)).toEqual(["op-1"]);
    expect(state.saveStatus).toBe("retrying");
  });

  it("withBatchBlocked marks only the submitted operations and stops auto-retry for them", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const enqueued = withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2);

    const state = withBatchBlocked(enqueued, ["op-1"], "缺少必填属性");

    const blocked = state.pendingOperations.find((p) => p.operation.operationId === "op-1");
    const unblocked = state.pendingOperations.find((p) => p.operation.operationId === "op-2");
    expect(blocked?.blocked).toBe(true);
    expect(blocked?.errorMessage).toBe("缺少必填属性");
    expect(unblocked?.blocked).toBe(false);
    expect(state.saveStatus).toBe("error");
  });

  it("withSaveStarted sets saveStatus=saving and clears the previous message", () => {
    const state = withSaveStarted({ ...initialRevisionState, saveMessage: "旧消息" });
    expect(state.saveStatus).toBe("saving");
    expect(state.saveMessage).toBeNull();
  });

  describe("selectEffectiveFeatures", () => {
    it("merges a pending CREATE_FEATURE on top of the server feature list", () => {
      const op = createOp("op-1", "f1");
      const state = withOperationEnqueued({ ...initialRevisionState, revisionId: "rev-1" }, op);

      const effective = selectEffectiveFeatures(state);

      expect(effective).toHaveLength(1);
      expect(effective[0]?.id).toBe("f1");
      expect(effective[0]?.featureType).toBe("WAYPOINT");
    });

    it("a pending DELETE_FEATURE hides a server-confirmed feature", () => {
      const serverFeature = {
        id: "f1",
        revisionId: "rev-1",
        featureType: "WAYPOINT",
        geometry: {},
        properties: {},
        createdAt: "x",
        updatedAt: "x",
      } as SemanticFeature;
      const loaded = withFeaturesLoaded(initialRevisionState, [serverFeature]);
      const deleteOp: EditOperationInput = {
        operationId: "op-del",
        type: "DELETE_FEATURE",
        payload: { featureId: "f1" },
      };
      const state = withOperationEnqueued(loaded, deleteOp);

      expect(selectEffectiveFeatures(state)).toEqual([]);
    });
  });
});
