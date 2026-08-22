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

  const group = new Group();
  group.add(mesh);
  group.position.set(x, y, z);
  group.userData.featureId = feature.id;
  return group;
}
