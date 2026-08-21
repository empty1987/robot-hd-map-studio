import type { MapSession, PointCloudManifest } from "@hdmap/contracts";

/**
 * manifest 接收 PointCloudManifest 的子集而非完整 PointCloudAsset，因为 studio-api 目前尚无
 * GET /point-cloud-assets/{assetId} 端点；坐标系(srid)和原点(origin)只能从
 * manifest 中获取。待后续 API 补全后可扩展为传完整资产对象。
 *
 * editLockLabel/saveStatusLabel 是 App.tsx 用 revision-store/statusText.ts 算好的展示
 * 字符串——session-shell 模块边界不允许它直接依赖 revision-store 的内部状态类型。
 */
interface SessionTopBarProps {
  session: MapSession;
  manifest: Pick<PointCloudManifest, "pointCloudAssetId" | "srid" | "origin"> | null;
  editLockLabel?: string;
  saveStatusLabel?: string;
}

/** 顶部会话栏:项目/会话/点云资产/坐标基准 + (M1-3a 起)编辑锁与保存状态。 */
export function SessionTopBar({
  session,
  manifest,
  editLockLabel,
  saveStatusLabel,
}: SessionTopBarProps) {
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
      {editLockLabel ? <span data-testid="edit-lock-status">{editLockLabel}</span> : null}
      {saveStatusLabel ? <span data-testid="save-status">{saveStatusLabel}</span> : null}
    </header>
  );
}
