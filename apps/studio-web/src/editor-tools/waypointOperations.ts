import type { EditOperationInput } from "@hdmap/contracts";

/** WAYPOINT 任务类型枚举——子阶段 A 只有这三种,子阶段 B 视需要追加。 */
export const WAYPOINT_TASK_TYPES = [
  { value: "PATROL_POINT", label: "巡更点" },
  { value: "PHOTO_POINT", label: "拍照点" },
  { value: "GATE_POINT", label: "门岗" },
] as const;

export interface WaypointFormValues {
  taskType: string;
  label: string;
  headingDeg: number;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 WAYPOINT 操作 payload
 * (geometry.type==="Point"、coordinates 为 [x,y,z] 三元组;properties 含
 * taskType/label/headingDeg,见 M1-3a 设计规格"与后端契约的对应关系")。
 * 纯函数,不发起任何 I/O——operationId/featureId 由调用方生成并传入,保证
 * "同一个 operationId 固定不变"这个幂等前提在调用点就已经成立。
 */
export function buildCreateWaypointOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: WaypointFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: { taskType: values.taskType, label: values.label, headingDeg: values.headingDeg },
    },
  };
}

export function buildUpdateWaypointOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: WaypointFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: { taskType: values.taskType, label: values.label, headingDeg: values.headingDeg },
    },
  };
}

export function buildDeleteFeatureOperation(
  operationId: string,
  featureId: string,
): EditOperationInput {
  return { operationId, type: "DELETE_FEATURE", payload: { featureId } };
}
