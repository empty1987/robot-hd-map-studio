import { useEffect, useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { SessionShell } from "./session-shell/SessionShell.js";
import { SessionTopBar } from "./session-shell/SessionTopBar.js";
import { useManifest } from "./session-shell/useManifest.js";
import { parseSessionUrl } from "./session-shell/parseSessionUrl.js";
import { ApiClientError, describeApiError } from "./api-client/errors.js";
import { SceneCanvas } from "./scene-renderer/SceneCanvas.js";
import { StatusBar } from "./scene-renderer/StatusBar.js";
import { ToolBar } from "./editor-tools/ToolBar.js";
import { FeatureInspectorPanel } from "./feature-inspector/FeatureInspectorPanel.js";
import { ValidationPanel } from "./validation-panel/ValidationPanel.js";
import { useEffectiveFeatures, useRevisionStore } from "./revision-store/useRevisionStore.js";
import { describeLockStatus, describeSaveStatus } from "./revision-store/statusText.js";

interface SessionContentProps {
  session: MapSession;
  sessionId: string;
  token: string;
}

function SessionContent({ session, sessionId, token }: SessionContentProps) {
  const { data: manifest, error, isLoading, failureReason } = useManifest(sessionId, token);

  const isProcessing =
    failureReason instanceof ApiClientError && failureReason.code === "MANIFEST_NOT_READY";

  const initialize = useRevisionStore((state) => state.initialize);
  const teardown = useRevisionStore((state) => state.teardown);
  const lockState = useRevisionStore((state) => state.lockState);
  const expiresAt = useRevisionStore((state) => state.expiresAt);
  const saveStatus = useRevisionStore((state) => state.saveStatus);
  const saveMessage = useRevisionStore((state) => state.saveMessage);
  // 复用 Task 7 新增的 useEffectiveFeatures():它已经用 useMemo 收敛了
  // features/pendingOperations/revisionId 三个原始字段的引用稳定性,避免重复
  // 实现"合并 pendingOperations/features"的逻辑,与 FeatureInspectorPanel/
  // SceneCanvas 保持一致的代码风格。
  const features = useEffectiveFeatures();
  const waypointCount = features.filter((f) => f.featureType === "WAYPOINT").length;
  const channelCount = features.filter((f) => f.featureType === "CHANNEL").length;
  const dockCount = features.filter((f) => f.featureType === "DOCK").length;
  const facilityCount = features.filter((f) => f.featureType === "FACILITY").length;
  const zoneCount = features.filter((f) => f.featureType === "ZONE").length;

  useEffect(() => {
    // initialize() 内部已经把 ApiClientError 转换成 withLockUnavailable 状态更新并
    // 展示给用户;这里的 .catch() 只是兜底吞掉极端情况下的非 ApiClientError 异常
    // (例如问题 3 修复前会被重新 throw 的分支),避免变成未处理的 Promise 拒绝。
    initialize(sessionId, token).catch(() => {});
    return () => teardown();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sessionId, token]);

  // Date.now() 是不纯函数,不能直接在渲染体内调用(react-hooks/purity)。
  // 用一个每秒刷新一次的 state 承载"当前时间",既满足编辑锁剩余秒数需要
  // 随时间推进展示,又把不纯调用限制在 effect 回调里而非渲染路径中。
  const [nowMs, setNowMs] = useState(() => Date.now());
  useEffect(() => {
    const intervalId = setInterval(() => setNowMs(Date.now()), 1000);
    return () => clearInterval(intervalId);
  }, []);

  const canEdit = lockState === "held";

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100vh" }}>
      <SessionTopBar
        session={session}
        manifest={manifest ?? null}
        editLockLabel={describeLockStatus(lockState, expiresAt, nowMs)}
        // saveMessage 携带具体原因(比如"草稿版本已更新,正在重新提交"),比
        // describeSaveStatus 只按粗粒度的 saveStatus 给出的通用文案更准确;
        // saved/idle 状态下 saveMessage 恒为 null,回退到通用文案,行为不变。
        saveStatusLabel={saveMessage ?? describeSaveStatus(saveStatus)}
      />
      <div style={{ flex: 1, position: "relative" }}>
        {isLoading || isProcessing ? (
          <div role="status">点云正在处理中…</div>
        ) : error ? (
          <div role="alert" data-testid="manifest-error">
            {error instanceof ApiClientError ? describeApiError(error) : "发生未知错误"}
          </div>
        ) : manifest ? (
          <>
            {canEdit ? <ToolBar /> : null}
            <SceneCanvas manifest={manifest} />
            <ValidationPanel sessionId={sessionId} token={token} />
            {canEdit ? <FeatureInspectorPanel /> : null}
            <StatusBar waypointCount={waypointCount} channelCount={channelCount} dockCount={dockCount} facilityCount={facilityCount} zoneCount={zoneCount} />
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
