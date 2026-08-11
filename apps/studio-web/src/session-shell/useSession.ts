import { useQuery } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import type { ApiClientError } from "../api-client/errors.js";

/**
 * 获取会话信息的 TanStack Query 钩子。
 *
 * 关键安全决策：
 * - queryKey 仅含 ["session", sessionId]，**不含 token**，避免敏感认证凭证被缓存键序列化
 * - token 作为构造参数传入 ApiClient，仅在请求时使用，不参与缓存管理
 *
 * - retry: false 因为 401/403/404 都是业务逻辑错误而非瞬时网络问题，重试无益且浪费资源
 */
export function useSession(sessionId: string, token: string) {
  return useQuery<MapSession, ApiClientError>({
    queryKey: ["session", sessionId],
    queryFn: () => new ApiClient({ token }).get<MapSession>(`/map-sessions/${sessionId}`),
    retry: false,
  });
}
