import { useStreamingStatsStore } from "../point-cloud-runtime/streamingStatsStore.js";

interface StatusBarProps {
  waypointCount: number;
}

/**
 * 底部状态条:流式八叉树可见点数/节点数/加载进度 + (M1-3a 起)当前草稿下的
 * WAYPOINT 计数。M0-6 起指标从"区块加载:N/M"(假设总共 N 个离散 chunk、加载完
 * 就是 100%)换成流式八叉树的可见集指标——流式加载没有固定的"加载完成"终点,
 * 可见点数/节点数随相机位置持续变化,progress 只反映"已加载节点占已知节点
 * 总数的比例",不代表点云已完整可见。真实帧率展示留待后续性能里程碑。
 */
export function StatusBar({ waypointCount }: StatusBarProps) {
  const { visiblePointCount, visibleNodeCount, progress } = useStreamingStatsStore();

  return (
    <footer data-testid="status-bar">
      <span>
        可见点数:{visiblePointCount.toLocaleString()} · 可见节点:{visibleNodeCount} · 进度:
        {Math.round(progress * 100)}%
      </span>
      <span>任务点:{waypointCount}</span>
    </footer>
  );
}
