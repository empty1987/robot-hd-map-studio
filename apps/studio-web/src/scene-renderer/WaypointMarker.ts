import { ConeGeometry, Group, Mesh, MeshBasicMaterial } from "three";
import type { SemanticFeature } from "@hdmap/contracts";

const MARKER_COLOR = 0x2f8f4e;
const SELECTED_COLOR = 0xffa500;
const MARKER_RADIUS = 0.3;
const MARKER_HEIGHT = 0.8;

interface WaypointGeometry {
  coordinates: [number, number, number];
}

interface WaypointProperties {
  headingDeg?: number;
}

/**
 * WAYPOINT 占位几何体:一个朝向 headingDeg 的圆锥(锥尖指示航向),不追求写实模型
 * ——子阶段 A 只验证协议闭环("拾取 → 贴地 → 建对象 → 提交 → 保存"),精细模型
 * 留待后续子阶段。group.userData.featureId 供 SceneCanvas 的点击拾取用
 * Raycaster.intersectObjects 命中后回查 featureId。
 */
export function buildWaypointMarker(feature: SemanticFeature, selected: boolean): Group {
  const geometry = feature.geometry as unknown as WaypointGeometry;
  const properties = feature.properties as unknown as WaypointProperties;
  const [x, y, z] = geometry.coordinates;
  const headingDeg = properties.headingDeg ?? 0;

  const mesh = new Mesh(
    new ConeGeometry(MARKER_RADIUS, MARKER_HEIGHT, 8),
    new MeshBasicMaterial({ color: selected ? SELECTED_COLOR : MARKER_COLOR }),
  );
  // ConeGeometry 默认沿 +Y 轴,先转到水平(+X)再按 headingDeg 绕 Z 轴转向,
  // 使锥尖在 XY 平面上指示航向;点云坐标系 Z 轴朝上。
  mesh.rotation.x = Math.PI / 2;
  mesh.rotation.z = (headingDeg * Math.PI) / 180;

  const group = new Group();
  group.add(mesh);
  group.position.set(x, y, z);
  group.userData.featureId = feature.id;
  return group;
}
