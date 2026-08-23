import type { ValidationIssue, ValidationRun } from "@hdmap/contracts";
import type { ApiClient } from "./client.js";

/**
 * ValidationModule 端点的类型化封装(M2-1 已定义的端点),供 validation-panel 的
 * TanStack Query hooks 调用——hooks 不自己拼 URL 字符串,与 revisionApi 同一约定。
 *
 * 后端 POST /validate 同步返回终态(PASSED/BLOCKED/FAILED),无需轮询:前端一次
 * 调用即得结果,再 listValidationIssues 取问题列表。
 */

/** 提交校验(要求会话已持编辑锁)。返回终态 ValidationRun。 */
export function triggerValidation(
  client: ApiClient,
  sessionId: string,
): Promise<ValidationRun> {
  return client.post<ValidationRun>(
    `/map-sessions/${sessionId}/revision/validate`,
    {},
  );
}

/** 读取单个校验运行(状态/摘要)。 */
export function getValidationRun(
  client: ApiClient,
  runId: string,
): Promise<ValidationRun> {
  return client.get<ValidationRun>(`/validation-runs/${runId}`);
}

/** 读取某次校验的问题列表(含 code/severity/message/featureId/anchor)。 */
export function listValidationIssues(
  client: ApiClient,
  runId: string,
): Promise<ValidationIssue[]> {
  return client.get<ValidationIssue[]>(`/validation-runs/${runId}/issues`);
}
