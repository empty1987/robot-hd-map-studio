import type { ChunkManifest, MapSession } from "@hdmap/contracts";

/**
 * manifest 接收 ChunkManifest 的子集而非完整 PointCloudAsset，因为 studio-api 目前尚无
 * GET /point-cloud-assets/{assetId} 端点；坐标系(srid)和原点(origin)只能从
 * manifest 中获取。待后续 API 补全后可扩展为传完整资产对象。
 */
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
