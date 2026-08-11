import type { ChunkManifest, MapSession } from "@hdmap/contracts";

interface SessionTopBarProps {
  session: MapSession;
  manifest: Pick<ChunkManifest, "pointCloudAssetId" | "srid" | "origin"> | null;
}

/** 顶部会话栏:只读展示项目/会话/点云资产/坐标基准,不含任何编辑入口。 */
export function SessionTopBar({ session, manifest }: SessionTopBarProps) {
  return (
    <header data-testid="session-top-bar">
      <span>会话:{session.id}</span>
      <span>状态:{session.status}</span>
      {manifest ? (
        <>
          <span>点云资产:{manifest.pointCloudAssetId}</span>
          <span>坐标系:EPSG:{manifest.srid}</span>
          <span>
            原点:({manifest.origin.x.toFixed(2)}, {manifest.origin.y.toFixed(2)},{" "}
            {manifest.origin.z.toFixed(2)})
          </span>
        </>
      ) : (
        <span>点云:加载中或尚未绑定</span>
      )}
    </header>
  );
}
