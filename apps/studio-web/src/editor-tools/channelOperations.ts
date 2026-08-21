import type { EditOperationInput } from "@hdmap/contracts";

/**
 * CHANNEL 的 direction 枚举——蓝图 7.3 节示例只给出 "BIDIRECTIONAL" 一个值,没有
 * 穷举完整取值范围,本片按 M1-3B 设计规格定义两个值。不设 BACKWARD:折线本身
 * 有隐含方向(坐标点先后顺序),需要反向单行的通道直接反过来点,不需要额外
 * 枚举值表达同一件事——避免"方向属性"和"坐标点顺序"两套东西同时表达方向、
 * 彼此可能矛盾。
 */
export const CHANNEL_DIRECTIONS = [
  { value: "FORWARD", label: "单向(沿绘制方向)" },
  { value: "BIDIRECTIONAL", label: "双向" },
] as const;

export interface ChannelFormValues {
  direction: string;
  widthMeters: number;
  speedLimitKph: number;
  enabled: boolean;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 CHANNEL 操作 payload
 * (geometry.type==="LineString"、coordinates 是 [x,y,z] 三元组的数组,至少 2 个;
 * properties 含 direction/widthMeters/speedLimitKph/enabled)。纯函数,不发起任何
 * I/O;points 的顺序原样保留(CHANNEL 折线坐标顺序即最终提交顺序,direction=
 * FORWARD 时的通行方向语义直接依赖这个顺序,不允许在这里做任何重排序)。
 */
export function buildCreateChannelOperation(
  operationId: string,
  featureId: string,
  points: GroundPosition[],
  values: ChannelFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "CHANNEL",
      geometry: { type: "LineString", coordinates: points.map((p) => [p.x, p.y, p.z]) },
      properties: {
        direction: values.direction,
        widthMeters: values.widthMeters,
        speedLimitKph: values.speedLimitKph,
        enabled: values.enabled,
      },
    },
  };
}

export function buildUpdateChannelOperation(
  operationId: string,
  featureId: string,
  points: GroundPosition[],
  values: ChannelFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "LineString", coordinates: points.map((p) => [p.x, p.y, p.z]) },
      properties: {
        direction: values.direction,
        widthMeters: values.widthMeters,
        speedLimitKph: values.speedLimitKph,
        enabled: values.enabled,
      },
    },
  };
}
