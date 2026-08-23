import { useStreamingStatsStore } from "../point-cloud-runtime/streamingStatsStore.js";

interface StatusBarProps {
  waypointCount: number;
  channelCount: number;
  dockCount: number;
  facilityCount: number;
  zoneCount: number;
}

/**
 * 底部状态条:流式八叉树可见点数/节点数/加载进度 + 当前草稿下的 WAYPOINT/CHANNEL/
 * DOCK/FACILITY/ZONE 计数(M1-3B 第二/三片起新增 DOCK/FACILITY/ZONE)。
 */
export function StatusBar({ waypointCount, channelCount, dockCount, facilityCount, zoneCount }: StatusBarProps) {
  const { visiblePointCount, visibleNodeCount, progress } = useStreamingStatsStore();

  return (
    <footer data-testid="status-bar">
      <span>
        可见点数:{visiblePointCount.toLocaleString()} · 可见节点:{visibleNodeCount} · 进度:
        {Math.round(progress * 100)}%
      </span>
      <span>
        任务点:{waypointCount} · 通道:{channelCount} · 停靠点:{dockCount} · 设施:{facilityCount} · 区域:{zoneCount}
      </span>
    </footer>
  );
}
