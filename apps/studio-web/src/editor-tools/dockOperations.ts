import type { EditOperationInput } from "@hdmap/contracts";

/**
 * DOCK 的类型枚举——沿用 M1-2 阶段测试夹具(docs/superpowers/plans/
 * 2026-08-13-m1-2-feature-module.md)已经验证过的简写("CHARGING" 而不是蓝图
 * 6.3 节类型草图里的 "CHARGING_DOCK";那份草图是最初"每个具体种类各自独立成
 * 顶层对象"的设计草图,M1-2 落地时已经收敛成"5 个 featureType 大类 + 各自的
 * xxxType 子属性"这个更简单的模型)。
 */
export const DOCK_TYPES = [
  { value: "CHARGING", label: "充电点" },
  { value: "PARKING", label: "停靠点" },
] as const;

export interface DockFormValues {
  dockType: string;
  headingDeg: number;
  clearanceMeters: number;
  /**
   * ADR-0001 第 4 节:选择 Local 坐标基准后机器人开机没有 GNSS 初始位姿,充电桩
   * 已知位姿可以直接作为 NDT 初始位姿——这个标志供 M2 ValidationModule 的
   * BIZ-3xx 门禁("没有定位锚点的地图禁止构建")读取,本片只负责让工程师能在
   * 编辑期标记它,不做任何跨对象/业务规则校验。
   */
  isLocalizationAnchor: boolean;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 DOCK 操作 payload
 * (geometry.type==="Point"、coordinates 为 [x,y,z] 三元组;properties 含
 * dockType/headingDeg/clearanceMeters/isLocalizationAnchor)。纯函数,不发起
 * 任何 I/O。`isLocalizationAnchor` 不在 FeatureStructuralValidator 的必填属性
 * 列表里(properties 是 additionalProperties:true),多带这个字段后端不会拒绝。
 */
export function buildCreateDockOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: DockFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "DOCK",
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: {
        dockType: values.dockType,
        headingDeg: values.headingDeg,
        clearanceMeters: values.clearanceMeters,
        isLocalizationAnchor: values.isLocalizationAnchor,
      },
    },
  };
}

export function buildUpdateDockOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: DockFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: {
        dockType: values.dockType,
        headingDeg: values.headingDeg,
        clearanceMeters: values.clearanceMeters,
        isLocalizationAnchor: values.isLocalizationAnchor,
      },
    },
  };
}
