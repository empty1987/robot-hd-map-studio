import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

/**
 * 底部状态条:chunk 加载/失败统计。真实多级 LOD 与帧率展示留待后续性能
 * 里程碑——M0 单 LOD 下没有有意义的 LOD 切换数字可展示。
 */
export function StatusBar() {
  const chunkStatus = useLoadingStatsStore((state) => state.chunkStatus);
  const statuses = Object.values(chunkStatus);
  const loaded = statuses.filter((status) => status === "loaded").length;
  const failed = statuses.filter((status) => status === "failed").length;
  const total = statuses.length;

  return (
    <footer data-testid="status-bar">
      <span>
        区块加载:{loaded}/{total}
      </span>
      {failed > 0 ? <span role="alert">部分区块加载失败:{failed}</span> : null}
    </footer>
  );
}
