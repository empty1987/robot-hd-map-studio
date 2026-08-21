import { create } from "zustand";

interface StreamingStats {
  visiblePointCount: number;
  visibleNodeCount: number;
  /** [0, 1],来自 PointCloudOctree.progress——已加载节点占已知节点总数的比例。 */
  progress: number;
}

interface StreamingStatsState extends StreamingStats {
  setStats: (stats: StreamingStats) => void;
  reset: () => void;
}

const initialStats: StreamingStats = { visiblePointCount: 0, visibleNodeCount: 0, progress: 0 };

/**
 * 流式八叉树的可见点数/节点数/加载进度——取代旧的 loadingStatsStore(按离散
 * chunk 记录加载/失败状态)。流式加载没有"总共 N 个 chunk、加载完就是 100%"
 * 这个前提:可见集随相机位置持续变化,SceneCanvas 的渲染循环里节流写入本 store,
 * 不是每帧都写(避免 60fps 触发 StatusBar 无意义的高频重渲染)。
 */
export const useStreamingStatsStore = create<StreamingStatsState>((set) => ({
  ...initialStats,
  setStats: (stats) => set(stats),
  reset: () => set(initialStats),
}));
