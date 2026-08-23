import type { EditOperationInput } from "@hdmap/contracts";

/** 蓝图 4.2 "设施域":停止线/减速带/门禁线三类,沿用简写惯例。 */
export const FACILITY_TYPES = [
  { value: "STOP_LINE", label: "停止线" },
  { value: "SPEED_BUMP", label: "减速带" },
  { value: "GATE_LINE", label: "门禁线" },
] as const;

export const RISK_LEVELS = [
  { value: "LOW", label: "低" },
  { value: "MEDIUM", label: "中" },
  { value: "HIGH", label: "高" },
] as const;

export interface FacilityFormValues {
  facilityType: string;
  riskLevel: string;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 双击手势本身会派发两次 click(浏览器行为:两次 down-up 各触发一次 click,detail
 * 分别为 1/2,再触发一次 dblclick),不是"只多一次"——因此双击收尾在末尾至少留下
 * 2 个坐标相同的重复点。用"持续剥离末尾连续重复坐标"取代"只砍最后一个",才能把
 * 这些重复点全部去掉而不残留退化的零长度线段。丢弃后点数 < 2 视为"没有画出合法
 * 的折线"。纯函数,不依赖 store 状态,独立可测。
 *
 * 与 toolStore.ts 中的 finalizeChannelDraftPoints 同构,按 Global Constraint 9 不抽取
 * 通用 finalizeLineStringDraftPoints,保持 CHANNEL 稳定。
 */
function stripTrailingDuplicatePoints(points: GroundPosition[]): GroundPosition[] {
  const result = [...points];
  while (result.length >= 2) {
    const last = result[result.length - 1]!;
    const prev = result[result.length - 2]!;
    if (last.x === prev.x && last.y === prev.y && last.z === prev.z) {
      result.pop();
    } else {
      break;
    }
  }
  return result;
}

export function finalizeFacilityDraftPoints(points: GroundPosition[]): GroundPosition[] | null {
  const withoutDuplicateClicks = stripTrailingDuplicatePoints(points);
  return withoutDuplicateClicks.length >= 2 ? withoutDuplicateClicks : null;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 FACILITY 操作 payload
 * (geometry.type==="LineString"、coordinates 是 [x,y,z] 三元组数组,至少 2 个;
 * properties 含 facilityType/riskLevel)。纯函数,不发起任何 I/O;points 的顺序原样
 * 保留(FACILITY 折线坐标顺序即最终提交顺序,前端不做重排序/去重,双击确认时去掉
 * 双击手势重复点除外)。
 */
export function buildCreateFacilityOperation(
  operationId: string,
  featureId: string,
  points: GroundPosition[],
  values: FacilityFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "FACILITY",
      geometry: { type: "LineString", coordinates: points.map((p) => [p.x, p.y, p.z]) },
      properties: { facilityType: values.facilityType, riskLevel: values.riskLevel },
    },
  };
}

export function buildUpdateFacilityOperation(
  operationId: string,
  featureId: string,
  points: GroundPosition[],
  values: FacilityFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "LineString", coordinates: points.map((p) => [p.x, p.y, p.z]) },
      properties: { facilityType: values.facilityType, riskLevel: values.riskLevel },
    },
  };
}
