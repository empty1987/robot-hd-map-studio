import { Box3, Vector3 } from "three";

const DEFAULT_VIEW_DISTANCE_FACTOR = 1.5;

/**
 * 计算"复位"视角:相机放在包围盒外侧等距位置,看向包围盒中心。
 * 不修改任何 Object3D,只返回坐标,方便单测;调用方(SceneCanvas)负责真正
 * 把结果应用到 camera/controls 上。
 */
export function computeResetView(boundingBox: Box3): {
  position: Vector3;
  target: Vector3;
} {
  const center = boundingBox.getCenter(new Vector3());
  const size = boundingBox.getSize(new Vector3());
  // 取包围盒最大维度作为半径基准,保证相机在任意维度都落在盒外;
  // 下限 1 避免退化(零厚度平面)导致半径为 0、相机贴到目标点上。
  const radius = Math.max(size.x, size.y, size.z, 1) * DEFAULT_VIEW_DISTANCE_FACTOR;

  return {
    position: new Vector3(
      center.x + radius,
      center.y + radius,
      center.z + radius,
    ),
    target: center,
  };
}

/**
 * 聚焦轨迹(对应 R 快捷键):相机看向轨迹包围盒中心,复用 computeResetView 的
 * 取景逻辑,入参是轨迹关键帧坐标而不是点云包围盒。空轨迹返回 null,调用方
 * 应保持当前视角不变。
 */
export function computeTrajectoryFocusView(
  positions: [number, number, number][],
): { position: Vector3; target: Vector3 } | null {
  if (positions.length === 0) {
    return null;
  }

  const box = new Box3();
  for (const [x, y, z] of positions) {
    box.expandByPoint(new Vector3(x, y, z));
  }

  return computeResetView(box);
}
