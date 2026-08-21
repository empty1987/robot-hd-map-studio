import { Raycaster, type Camera, type Points, type Ray } from "three";
import type { GroundPickResult } from "./pickGround.js";

/**
 * 命中判定半径(世界单位)。flat 模式没有 Potree 那套 GPU 拾取通道(见
 * pickGround.ts 的 PointCloudOctree.pick()),退化成 Three.js 内置的
 * Raycaster 逐点测试——只在点击时算一次(不是每帧),对 flat 模式的点数上限
 * (FULL_LOAD_MAX_POINTS,数百万级)是一次性开销,可接受。半径取值参考真实
 * 数据(GlobalMap.pcd)的点间距量级,过小会经常点不中,过大会误命中远处的点。
 */
const PICK_THRESHOLD_WORLD_UNITS = 0.3;

/**
 * flat 模式(THREE.Points,见 loadFlatPointCloud.ts)下的贴地拾取,行为对齐
 * pickGround.ts 的"命中即可信,不做密度/法线级检测"判据——没有法线数据,
 * normal 恒为 null。
 */
export function pickGroundFlat(pointCloud: Points, camera: Camera, ray: Ray): GroundPickResult {
  const raycaster = new Raycaster();
  raycaster.params.Points = { threshold: PICK_THRESHOLD_WORLD_UNITS };
  raycaster.set(ray.origin, ray.direction);
  raycaster.camera = camera;

  const hits = raycaster.intersectObject(pointCloud, false);
  if (hits.length === 0) {
    return { confident: false };
  }
  const nearest = hits[0]!;
  return {
    confident: true,
    position: { x: nearest.point.x, y: nearest.point.y, z: nearest.point.z },
    normal: null,
  };
}
