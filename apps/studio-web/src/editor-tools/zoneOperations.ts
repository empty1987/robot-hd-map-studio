import type { EditOperationInput } from "@hdmap/contracts";

/** 蓝图 4.2 "区域域":禁行区/限速区/减速区/电子围栏。M1 只存标签,编码进 Lanelet2 是 M2 职责(ADR §6.1)。 */
export const ZONE_TYPES = [
  { value: "NO_GO_ZONE", label: "禁行区" },
  { value: "SPEED_ZONE", label: "限速区" },
  { value: "SLOW_ZONE", label: "减速区" },
  { value: "GEOFENCE", label: "电子围栏" },
] as const;

export interface ZoneFormValues {
  zoneType: string;
  enabled: boolean;
  /** 限速值,始终显示但可选(留空为 null)。 */
  speedLimitKph: number | null;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 双击结束绘制去重 + Polygon 闭合:
 * 1. 双击手势本身会派发两次 click(浏览器行为:两次 down-up 各触发一次 click,再触发
 *    一次 dblclick),不是"只多一次"——持续剥离末尾连续重复坐标,而非只砍最后一个,
 *    否则会在闭合环中间残留一条退化的零长度边。
 * 2. 若首尾不重合,追加首点闭合(满足后端 Polygon 外环首尾坐标相同)
 * 3. 闭合后点数 ≥ 4 返回(用户至少 3 个不同顶点 + 闭合点),否则 null
 *
 * 纯函数,不依赖 store 状态,独立可测。与 finalizeFacilityDraftPoints 同构但多闭合步骤,
 * 按 Global Constraint 9 不抽取通用 finalize,保持既有切片稳定。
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

export function finalizeZoneDraftPoints(points: GroundPosition[]): GroundPosition[] | null {
  const withoutDuplicateClicks = stripTrailingDuplicatePoints(points);
  if (withoutDuplicateClicks.length === 0) {
    return null;
  }
  // 首尾不重合则追加首点闭合
  const first = withoutDuplicateClicks[0]!;
  const last = withoutDuplicateClicks[withoutDuplicateClicks.length - 1]!;
  const isClosed = first.x === last.x && first.y === last.y && first.z === last.z;
  const ring = isClosed ? withoutDuplicateClicks : [...withoutDuplicateClicks, first];
  return ring.length >= 4 ? ring : null;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 ZONE 操作 payload
 * (geometry.type==="Polygon"、coordinates=[外环] 是 [x,y,z] 三元组数组的数组;
 * properties 含 zoneType/enabled/speedLimitKph)。纯函数,不发起任何 I/O。
 * ring 已闭合(首尾重合),原样保留顺序。
 */
export function buildCreateZoneOperation(
  operationId: string,
  featureId: string,
  ring: GroundPosition[],
  values: ZoneFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "ZONE",
      geometry: { type: "Polygon", coordinates: [ring.map((p) => [p.x, p.y, p.z])] },
      properties: { zoneType: values.zoneType, enabled: values.enabled, speedLimitKph: values.speedLimitKph },
    },
  };
}

export function buildUpdateZoneOperation(
  operationId: string,
  featureId: string,
  ring: GroundPosition[],
  values: ZoneFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "Polygon", coordinates: [ring.map((p) => [p.x, p.y, p.z])] },
      properties: { zoneType: values.zoneType, enabled: values.enabled, speedLimitKph: values.speedLimitKph },
    },
  };
}
