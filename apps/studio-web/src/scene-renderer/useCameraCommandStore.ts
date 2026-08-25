import { create } from "zustand";

/**
 * 相机聚焦命令——validation-panel(生产者)与 SceneCanvas(消费者)两个兄弟组件
 * 的桥接。validation-panel 点击问题项调 focusOn(anchor, featureId),SceneCanvas
 * 订阅 focusTarget 变化后瞬切相机 + 高亮对象,再 clear() 消费掉命令。
 *
 * 与 toolStore 同一模式(模块级 Zustand store),不经过 App 的 ref 穿透。
 * 这是相机联动的唯一通道,刻意只暴露"飞到某点+高亮某对象"一个原子命令,
 * 不暴露 controls/camera 实例(SceneCanvas 内部状态不外泄)。
 */
export interface CameraFocusTarget {
  anchor: { x: number; y: number; z: number };
  featureId: string | null;
}

interface CameraCommandState {
  focusTarget: CameraFocusTarget | null;
  /** 写入聚焦命令。featureId 为 null 时只移动相机不高亮对象(跨对象问题)。 */
  focusOn: (anchor: { x: number; y: number; z: number }, featureId: string | null) => void;
  /** 消费命令,清空 focusTarget。 */
  clear: () => void;
}

export const useCameraCommandStore = create<CameraCommandState>((set) => ({
  focusTarget: null,
  focusOn: (anchor, featureId) => set({ focusTarget: { anchor, featureId } }),
  clear: () => set({ focusTarget: null }),
}));
