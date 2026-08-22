import { CylinderGeometry, Group, Mesh, MeshBasicMaterial } from "three";
import type { SemanticFeature } from "@hdmap/contracts";

const MARKER_COLOR = 0x3d5afe;
const SELECTED_COLOR = 0xffa500;
const MARKER_RADIUS = 0.35;
const MARKER_HEIGHT = 0.6;

interface DockGeometry {
  coordinates: [number, number, number];
}

/**
 * DOCK 占位几何体:一个圆柱,与 WAYPOINT 的圆锥(buildWaypointMarker)区分开,
 * 避免两类单点对象在场景里混淆——不画航向指示,DOCK 的 headingDeg 语义是
 * "停靠朝向"而不是"面朝方向",本片不追求写实模型,也不对 isLocalizationAnchor
 * 做视觉区分(不是"做"清单要求的能力,YAGNI)。
 */
export function buildDockMarker(feature: SemanticFeature, selected: boolean): Group {
  const geometry = feature.geometry as unknown as DockGeometry;
  const [x, y, z] = geometry.coordinates;

  const mesh = new Mesh(
    new CylinderGeometry(MARKER_RADIUS, MARKER_RADIUS, MARKER_HEIGHT, 12),
    new MeshBasicMaterial({ color: selected ? SELECTED_COLOR : MARKER_COLOR }),
  );
  // CylinderGeometry 默认沿本地 +Y 轴,但点云坐标系 Z 轴朝上(EPSG:4547 投影坐标,
  // Z 是高程)——不转的话圆柱在世界系下是水平躺着的,不是"竖直的停靠点标记"。
  // 与 WaypointMarker.ts 让圆锥竖直用的是同一行(那边额外叠加了朝向旋转,这里
  // 不需要朝向,只需要这一行把默认水平轴转成竖直)。
  mesh.rotation.x = Math.PI / 2;

  const group = new Group();
  group.add(mesh);
  group.position.set(x, y, z);
  group.userData.featureId = feature.id;
  return group;
}
