import type {
  AcquireLockResponse,
  MapRevision,
  SemanticFeature,
  SubmitOperationsRequest,
  SubmitOperationsResponse,
} from "@hdmap/contracts";
import type { ApiClient } from "./client.js";

/**
 * RevisionModule/FeatureModule 端点的类型化封装(M1-1/M1-2 已定义、未修改的端点),
 * 供 revision-store 调用——store 不自己拼 URL 字符串,避免各处散落。
 */

export function acquireOrRenewLock(
  client: ApiClient,
  sessionId: string,
): Promise<AcquireLockResponse> {
  return client.post<AcquireLockResponse>(`/map-sessions/${sessionId}/revision/lock`, {});
}

export function releaseLock(
  client: ApiClient,
  revisionId: string,
  lockToken: string,
): Promise<void> {
  return client.del(`/map-revisions/${revisionId}/lock`, { "X-Lock-Token": lockToken });
}

export function submitFeatureOperations(
  client: ApiClient,
  revisionId: string,
  lockToken: string,
  request: SubmitOperationsRequest,
): Promise<SubmitOperationsResponse> {
  return client.post<SubmitOperationsResponse>(
    `/map-revisions/${revisionId}/feature-operations`,
    request,
    { "X-Lock-Token": lockToken },
  );
}

export function getRevision(client: ApiClient, revisionId: string): Promise<MapRevision> {
  return client.get<MapRevision>(`/map-revisions/${revisionId}`);
}

export function listFeatures(
  client: ApiClient,
  revisionId: string,
): Promise<SemanticFeature[]> {
  return client.get<SemanticFeature[]>(`/map-revisions/${revisionId}/features`);
}
