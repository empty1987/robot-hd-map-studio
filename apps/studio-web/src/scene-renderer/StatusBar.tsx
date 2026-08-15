import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

interface StatusBarProps {
  waypointCount: number;
}

/**
 * 底部状态条:chunk 加载/失败统计 + (M1-3a 起)当前草稿下的 WAYPOINT 计数。
 * waypointCount 计数本身也是"WAYPOINT 创建 → 自动保存 → 刷新后仍在"这条链路
 * 最直接的可观察验证信号,e2e 用它断言持久化成功,不依赖对已保存对象的
 * 像素级重新拾取。真实多级 LOD 与帧率展示留待后续性能里程碑。
 */
export function StatusBar({ waypointCount }: StatusBarProps) {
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
      <span>任务点:{waypointCount}</span>
      {failed > 0 ? <span role="alert">部分区块加载失败:{failed}</span> : null}
    </footer>
  );
}
