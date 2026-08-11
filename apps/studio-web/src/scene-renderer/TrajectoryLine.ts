import { BufferGeometry, Float32BufferAttribute, Line, LineBasicMaterial } from "three";
import type { TrajectoryKeyframe } from "@hdmap/contracts";

/**
 * 把轨迹关键帧序列转换为一条 THREE.Line。按 sequence 升序连接,不做插值/平滑,
 * 与蓝图"机器人轨迹以三维折线表示"的要求一致。
 */
export function buildTrajectoryLine(
  keyframes: TrajectoryKeyframe[],
): Line<BufferGeometry, LineBasicMaterial> {
  const sorted = [...keyframes].sort((a, b) => a.sequence - b.sequence);
  const positions = new Float32Array(sorted.length * 3);
  sorted.forEach((keyframe, index) => {
    positions[index * 3] = keyframe.position[0]!;
    positions[index * 3 + 1] = keyframe.position[1]!;
    positions[index * 3 + 2] = keyframe.position[2]!;
  });

  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));

  const material = new LineBasicMaterial({ color: 0xffaa00 });
  return new Line(geometry, material);
}

/** 提取轨迹关键帧坐标数组,供 cameraControls.computeTrajectoryFocusView 使用。 */
export function trajectoryPositions(keyframes: TrajectoryKeyframe[]): [number, number, number][] {
  return keyframes.map(
    (keyframe) => [keyframe.position[0]!, keyframe.position[1]!, keyframe.position[2]!] as const,
  ) as [number, number, number][];
}
