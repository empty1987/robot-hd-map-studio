import type { Camera, Ray, WebGLRenderer } from "three";
import type { PointCloudOctree } from "@pnext/three-loader";

export interface GroundPick {
  confident: true;
  position: { x: number; y: number; z: number };
  normal: { x: number; y: number; z: number } | null;
}

export interface GroundMiss {
  confident: false;
}

export type GroundPickResult = GroundPick | GroundMiss;

/**
 * 封装 PointCloudOctree.pick() 的 MVP 贴地判定:命中即可信,不做密度/法线级检测
 * (子阶段 A 的简化判据,demo fixture 本身是稀疏合成点云,精细算法留待后续子阶段——
 * 见 M1-3a 设计规格"范围边界")。未命中或命中结果缺少 position 都视为不可信,
 * 调用方必须据此阻止创建对象,不得虚构 Z 值。
 */
export function pickGround(
  pointCloud: PointCloudOctree,
  renderer: WebGLRenderer,
  camera: Camera,
  ray: Ray,
): GroundPickResult {
  const hit = pointCloud.pick(renderer, camera, ray);
  if (!hit || !hit.position) {
    return { confident: false };
  }
  return {
    confident: true,
    position: { x: hit.position.x, y: hit.position.y, z: hit.position.z },
    normal: hit.normal ? { x: hit.normal.x, y: hit.normal.y, z: hit.normal.z } : null,
  };
}
