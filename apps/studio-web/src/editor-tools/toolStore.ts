import { create } from "zustand";

export type ToolMode = "select" | "create-waypoint";

export interface PendingWaypointDraft {
  featureId: string;
  position: { x: number; y: number; z: number };
}

interface ToolStoreState {
  mode: ToolMode;
  selectedFeatureId: string | null;
  /** 拾取成功、等待表单确认的临时 WAYPOINT。 */
  draft: PendingWaypointDraft | null;
  /** 拾取失败(pickGround confident:false)时的用户提示。 */
  pickError: string | null;
  setMode: (mode: ToolMode) => void;
  selectFeature: (featureId: string | null) => void;
  startDraft: (draft: PendingWaypointDraft) => void;
  clearDraft: () => void;
  setPickError: (message: string | null) => void;
}

/**
 * 编辑工具的纯 UI 状态(工具模式、选中对象、待确认草稿),与 revision-store 分离——
 * CLAUDE.md 模块边界:editor-tools 不直接改数据库模型,revision-store 不混入相机/
 * 场景对象;这个 store 只管"用户正在做什么",不管"服务端状态是什么"。
 */
export const useToolStore = create<ToolStoreState>((set) => ({
  mode: "select",
  selectedFeatureId: null,
  draft: null,
  pickError: null,
  setMode: (mode) => set({ mode, selectedFeatureId: null, draft: null, pickError: null }),
  selectFeature: (selectedFeatureId) => set({ selectedFeatureId }),
  startDraft: (draft) => set({ draft, pickError: null }),
  clearDraft: () => set({ draft: null }),
  setPickError: (pickError) => set({ pickError }),
}));
