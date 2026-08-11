import { useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { SessionShell } from "./session-shell/SessionShell.js";
import { SessionTopBar } from "./session-shell/SessionTopBar.js";
import { useManifest } from "./session-shell/useManifest.js";
import { parseSessionUrl } from "./session-shell/parseSessionUrl.js";
import { ApiClientError, describeApiError } from "./api-client/errors.js";
import { SceneCanvas } from "./scene-renderer/SceneCanvas.js";
import { StatusBar } from "./scene-renderer/StatusBar.js";

interface SessionContentProps {
  session: MapSession;
  sessionId: string;
  token: string;
}

function SessionContent({ session, sessionId, token }: SessionContentProps) {
  const { data: manifest, error, isLoading, failureReason } = useManifest(sessionId, token);

  const isProcessing =
    failureReason instanceof ApiClientError && failureReason.code === "MANIFEST_NOT_READY";

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100vh" }}>
      <SessionTopBar session={session} manifest={manifest ?? null} />
      <div style={{ flex: 1, position: "relative" }}>
        {isLoading || isProcessing ? (
          <div role="status">点云正在处理中…</div>
        ) : error ? (
          <div role="alert" data-testid="manifest-error">
            {error instanceof ApiClientError ? describeApiError(error) : "发生未知错误"}
          </div>
        ) : manifest ? (
          <>
            <SceneCanvas manifest={manifest} />
            <StatusBar />
          </>
        ) : (
          <div role="alert">manifest 数据为空</div>
        )}
      </div>
    </div>
  );
}

function App() {
  const [queryClient] = useState(() => new QueryClient());
  const [sessionParams] = useState(() => parseSessionUrl(window.location));

  if (!sessionParams) {
    return <div role="alert">无效的会话链接,请检查 URL 是否包含 sessionId 与 token</div>;
  }

  return (
    <QueryClientProvider client={queryClient}>
      <SessionShell sessionId={sessionParams.sessionId} token={sessionParams.token}>
        {(session) => (
          <SessionContent
            session={session}
            sessionId={sessionParams.sessionId}
            token={sessionParams.token}
          />
        )}
      </SessionShell>
    </QueryClientProvider>
  );
}

export default App;
