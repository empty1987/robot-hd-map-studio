import type { ReactNode } from "react";
import type { MapSession } from "@hdmap/contracts";
import { ApiClientError, describeApiError } from "../api-client/errors.js";
import { useSession } from "./useSession.js";

interface SessionShellProps {
  sessionId: string;
  token: string;
  children: (session: MapSession) => ReactNode;
}

/**
 * 会话鉴权门控:未获取到有效会话前不渲染任何子内容(不暴露 3D 画布)。
 * 401/403/404/网络错误都展示明确的全屏阻塞态,不静默。
 */
export function SessionShell({ sessionId, token, children }: SessionShellProps) {
  const { data, error, isLoading } = useSession(sessionId, token);

  if (isLoading) {
    return <div role="status">正在加载会话…</div>;
  }

  if (error) {
    const message = error instanceof ApiClientError ? describeApiError(error) : "发生未知错误";
    return (
      <div role="alert" data-testid="session-error">
        {message}
      </div>
    );
  }

  // 理论不可达：useQuery 成功时总是返回 data。此分支仅为 TypeScript 类型收窄之用。
  if (!data) {
    return <div role="alert">会话数据为空</div>;
  }

  return <>{children(data)}</>;
}
