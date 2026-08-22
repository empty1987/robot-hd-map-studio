import { create } from "zustand";
import { finalizeFacilityDraftPoints } from "./facilityOperations.js";
import { finalizeZoneDraftPoints } from "./zoneOperations.js";

export type ToolMode =
  | "select"
  | "create-waypoint"
  | "create-channel"
  | "create-dock"
  | "create-facility"
  | "create-zone";

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

export interface PendingWaypointDraft {
  featureType: "WAYPOINT";
  featureId: string;
  position: GroundPosition;
}

export interface PendingChannelDraft {
  featureType: "CHANNEL";
  featureId: string;
  points: GroundPosition[];
}

export interface PendingDockDraft {
  featureType: "DOCK";
  featureId: string;
  position: GroundPosition;
}

export interface PendingFacilityDraft {
  featureType: "FACILITY";
  featureId: string;
  points: GroundPosition[];
}

export interface PendingZoneDraft {
  featureType: "ZONE";
  featureId: string;
  points: GroundPosition[];
}

export type PendingDraft =
  | PendingWaypointDraft
  | PendingChannelDraft
  | PendingDockDraft
  | PendingFacilityDraft
  | PendingZoneDraft;

/**
 * 双击结束绘制时,浏览器会先派发两次 click 再派发 dblclick——第二次 click 已经
 * 把双击手势本身的落点追加进了累计数组,这个点不代表用户的真实绘制意图,需要
 * 丢弃。丢弃后点数 < 2 视为"没有画出合法的折线"。纯函数,不依赖 store 状态,
 * 独立可测(见 M1-3B 设计规格"数据流"一节)。
 */
export function finalizeChannelDraftPoints(points: GroundPosition[]): GroundPosition[] | null {
  const withoutDuplicateClick = points.slice(0, -1);
  return withoutDuplicateClick.length >= 2 ? withoutDuplicateClick : null;
}

interface ToolStoreState {
  mode: ToolMode;
  selectedFeatureId: string | null;
  /** 拾取/绘制完成、等待表单确认的临时对象——WAYPOINT 单次拾取即可确认,
   * CHANNEL 要先经过 channelDraftPoints 的多点累计 + 双击确认才会产生。 */
  draft: PendingDraft | null;
  /** CHANNEL 绘制中、尚未双击确认的累计落点;非 create-channel 模式或还没开始点
   * 时恒为 null。与 draft 严格分离:只有 draft 非空时 feature-inspector 才弹表单,
   * 否则用户每点一次地面就会弹一次表单,体验不可用(见 M1-3B 设计规格全局约束)。 */
  channelDraftPoints: GroundPosition[] | null;
  /** FACILITY 绘制中、尚未双击确认的累计落点;与 channelDraftPoints 同构,
   * 与 draft 严格分离(见 channelDraftPoints 注释)。 */
  facilityDraftPoints: GroundPosition[] | null;
  /** ZONE 绘制中、尚未双击确认的累计落点;与 channelDraftPoints/facilityDraftPoints 同构,
   * 与 draft 严格分离(见 channelDraftPoints 注释)。 */
  zoneDraftPoints: GroundPosition[] | null;
  /** 拾取失败(pickGround confident:false)或绘制点数不足时的用户提示。 */
  pickError: string | null;
  setMode: (mode: ToolMode) => void;
  selectFeature: (featureId: string | null) => void;
  startWaypointDraft: (featureId: string, position: GroundPosition) => void;
  startDockDraft: (featureId: string, position: GroundPosition) => void;
  addChannelDraftPoint: (position: GroundPosition) => void;
  /** 双击结束绘制:按 finalizeChannelDraftPoints 的规则去掉双击手势本身产生的
   * 多余落点,点数足够则产生 draft,不够则清空并提示错误。 */
  finishChannelDraft: (featureId: string) => void;
  /** Escape 取消绘制中的通道,不产生任何操作,不影响已存在的 draft。 */
  cancelChannelDraft: () => void;
  addFacilityDraftPoint: (position: GroundPosition) => void;
  /** 双击结束 FACILITY 绘制:按 finalizeFacilityDraftPoints 去掉双击重复点,
   * 点数足够则产生 draft,不够则清空并提示错误。 */
  finishFacilityDraft: (featureId: string) => void;
  /** Escape 取消绘制中的设施线,不产生任何操作,不影响已存在的 draft。 */
  cancelFacilityDraft: () => void;
  addZoneDraftPoint: (position: GroundPosition) => void;
  /** 双击结束 ZONE 绘制:按 finalizeZoneDraftPoints 去掉双击重复点并闭合多边形,
   * 点数足够则产生 draft,不够则清空并提示错误。 */
  finishZoneDraft: (featureId: string) => void;
  /** Escape 取消绘制中的区域,不产生任何操作,不影响已存在的 draft。 */
  cancelZoneDraft: () => void;
  clearDraft: () => void;
  setPickError: (message: string | null) => void;
}

/**
 * 编辑工具的纯 UI 状态(工具模式、选中对象、待确认草稿),与 revision-store 分离——
 * CLAUDE.md 模块边界:editor-tools 不直接改数据库模型,revision-store 不混入相机/
 * 场景对象;这个 store 只管"用户正在做什么",不管"服务端状态是什么"。
 */
export const useToolStore = create<ToolStoreState>((set, get) => ({
  mode: "select",
  selectedFeatureId: null,
  draft: null,
  channelDraftPoints: null,
  facilityDraftPoints: null,
  zoneDraftPoints: null,
  pickError: null,
  setMode: (mode) =>
    set({
      mode,
      selectedFeatureId: null,
      draft: null,
      pickError: null,
      channelDraftPoints: null,
      facilityDraftPoints: null,
      zoneDraftPoints: null,
    }),
  selectFeature: (selectedFeatureId) => set({ selectedFeatureId }),
  startWaypointDraft: (featureId, position) =>
    set({ draft: { featureType: "WAYPOINT", featureId, position }, pickError: null }),
  startDockDraft: (featureId, position) =>
    set({ draft: { featureType: "DOCK", featureId, position }, pickError: null }),
  addChannelDraftPoint: (position) =>
    set((state) => ({
      channelDraftPoints: state.channelDraftPoints
        ? [...state.channelDraftPoints, position]
        : [position],
      pickError: null,
    })),
  finishChannelDraft: (featureId) => {
    const points = get().channelDraftPoints;
    if (!points) {
      return;
    }
    const finalized = finalizeChannelDraftPoints(points);
    if (!finalized) {
      set({ channelDraftPoints: null, pickError: "通道至少需要 2 个落点,已取消本次绘制" });
      return;
    }
    set({
      channelDraftPoints: null,
      pickError: null,
      draft: { featureType: "CHANNEL", featureId, points: finalized },
    });
  },
  cancelChannelDraft: () => set({ channelDraftPoints: null }),
  addFacilityDraftPoint: (position) =>
    set((state) => ({
      facilityDraftPoints: state.facilityDraftPoints
        ? [...state.facilityDraftPoints, position]
        : [position],
      pickError: null,
    })),
  finishFacilityDraft: (featureId) => {
    const points = get().facilityDraftPoints;
    if (!points) {
      return;
    }
    const finalized = finalizeFacilityDraftPoints(points);
    if (!finalized) {
      set({ facilityDraftPoints: null, pickError: "设施至少需要 2 个落点,已取消本次绘制" });
      return;
    }
    set({
      facilityDraftPoints: null,
      pickError: null,
      draft: { featureType: "FACILITY", featureId, points: finalized },
    });
  },
  cancelFacilityDraft: () => set({ facilityDraftPoints: null }),
  addZoneDraftPoint: (position) =>
    set((state) => ({
      zoneDraftPoints: state.zoneDraftPoints ? [...state.zoneDraftPoints, position] : [position],
      pickError: null,
    })),
  finishZoneDraft: (featureId) => {
    const points = get().zoneDraftPoints;
    if (!points) {
      return;
    }
    const finalized = finalizeZoneDraftPoints(points);
    if (!finalized) {
      set({ zoneDraftPoints: null, pickError: "区域至少需要 3 个落点,已取消本次绘制" });
      return;
    }
    set({
      zoneDraftPoints: null,
      pickError: null,
      draft: { featureType: "ZONE", featureId, points: finalized },
    });
  },
  cancelZoneDraft: () => set({ zoneDraftPoints: null }),
  clearDraft: () => set({ draft: null }),
  setPickError: (pickError) => set({ pickError }),
}));
