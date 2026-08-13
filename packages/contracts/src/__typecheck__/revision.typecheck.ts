import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SubmitOperationsRequest,
  SubmitOperationsResponse,
} from "../index.js";

// 断言 1:MapRevision 必须携带版本号与锁状态字段。
const sampleRevision: MapRevision = {
  id: "11111111-1111-1111-1111-111111111111",
  sessionId: "22222222-2222-2222-2222-222222222222",
  version: 0,
  lockHolderSubject: null,
  lockExpiresAt: null,
  createdAt: "2026-08-12T00:00:00Z",
  updatedAt: "2026-08-12T00:00:00Z",
};

// 断言 2:AcquireLockResponse 必须同时带回 revisionId 与 lockToken——
// 获取锁的第一次调用可能同时是"创建草稿"的时刻,前端此前不知道 revisionId。
const sampleLockResponse: AcquireLockResponse = {
  revisionId: sampleRevision.id,
  lockToken: "33333333-3333-3333-3333-333333333333",
  expiresAt: "2026-08-12T00:00:45Z",
  version: 0,
};

// 断言 3:EditOperationInput.payload 是自由格式对象,RevisionModule 不解析其内容。
const sampleOperation: EditOperationInput = {
  operationId: "44444444-4444-4444-4444-444444444444",
  type: "NOOP",
  payload: { anything: "goes here" },
};

// 断言 4:SubmitOperationsRequest 带 expectedVersion,用于乐观并发冲突检测。
const sampleRequest: SubmitOperationsRequest = {
  expectedVersion: 0,
  operations: [sampleOperation],
};

// 断言 5:SubmitOperationsResponse 回传新版本号与实际应用的操作数
// (纯重试场景 appliedCount 为 0,不代表提交失败)。
const sampleResponse: SubmitOperationsResponse = {
  version: 1,
  appliedCount: 1,
};

void sampleRevision;
void sampleLockResponse;
void sampleRequest;
void sampleResponse;
