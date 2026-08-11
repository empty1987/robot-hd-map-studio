export interface SessionUrlParams {
  sessionId: string;
  token: string;
}

/**
 * 从形如 /session/{sessionId}?token=... 的 URL 中解析会话 ID 与鉴权 token。
 * 解析失败(路径不匹配、缺 token)返回 null,调用方需要展示明确的错误态,
 * 不静默回退到某个默认会话。
 */
export function parseSessionUrl(
  location: Pick<Location, "pathname" | "search">,
): SessionUrlParams | null {
  const match = /^\/session\/([^/]+)\/?$/.exec(location.pathname);
  const sessionId = match?.[1];
  if (!sessionId) {
    return null;
  }

  const token = new URLSearchParams(location.search).get("token");
  if (!token) {
    return null;
  }

  return { sessionId, token };
}
