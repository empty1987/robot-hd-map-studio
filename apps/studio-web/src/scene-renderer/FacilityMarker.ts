import {
  BufferGeometry,
  Float32BufferAttribute,
  Group,
  Line,
  LineBasicMaterial,
  Mesh,
  MeshBasicMaterial,
  SphereGeometry,
} from "three";
import type { SemanticFeature } from "@hdmap/contracts";

/** FACILITY 设施线用深橙,与 CHANNEL(绿 0x2f8f4e)区分,避免两类折线混淆。 */
const LINE_COLOR = 0xb26a00;
/** 选中态橙色,与 WaypointMarker/ChannelMarker 的选中色保持同一套配色约定。 */
const SELECTED_COLOR = 0xffa500;
/** 绘制中预览的颜色,与已确认对象(橙/绿)、轨迹(黄)都能区分开。 */
const DRAFT_COLOR = 0x00e5ff;
const DRAFT_POINT_RADIUS = 0.2;

interface FacilityGeometry {
  coordinates: [number, number, number][];
}

interface DraftPoint {
  x: number;
  y: number;
  z: number;
}

function lineFromCoordinates(coordinates: [number, number, number][], color: number): Line {
  const positions = new Float32Array(coordinates.length * 3);
  coordinates.forEach(([x, y, z], index) => {
    positions[index * 3] = x;
    positions[index * 3 + 1] = y;
    positions[index * 3 + 2] = z;
  });
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));
  return new Line(geometry, new LineBasicMaterial({ color }));
}

/**
 * FACILITY 设施折线 marker:按 geometry.coordinates 顺序连成一条 THREE.Line,不追求
 * 写实模型(不画宽度/方向)——本片只验证协议闭环,精细可视化留待后续切片,与
 * ChannelMarker/WaypointMarker 的取舍一致。group.userData.featureId 供 SceneCanvas
 * 的点击拾取用 Raycaster.intersectObjects 命中后回查 featureId。
 */
export function buildFacilityMarker(feature: SemanticFeature, selected: boolean): Group {
  const geometry = feature.geometry as unknown as FacilityGeometry;
  const line = lineFromCoordinates(geometry.coordinates, selected ? SELECTED_COLOR : LINE_COLOR);

  const group = new Group();
  group.add(line);
  group.userData.featureId = feature.id;
  return group;
}

/**
 * 绘制中的设施线预览:只有 1 个点时画一个小球占位(此时还不构成折线,用户需要
 * 看到自己点下的第一个落点在哪);≥2 个点时画一条折线。不设 userData.featureId
 * ——预览不是已确认对象,不参与点击拾取选中。
 */
export function buildFacilityDraftPreview(points: DraftPoint[]): Group {
  const group = new Group();
  if (points.length === 0) {
    return group;
  }
  if (points.length === 1) {
    const [point] = points;
    const mesh = new Mesh(
      new SphereGeometry(DRAFT_POINT_RADIUS, 8, 8),
      new MeshBasicMaterial({ color: DRAFT_COLOR }),
    );
    mesh.position.set(point!.x, point!.y, point!.z);
    group.add(mesh);
    return group;
  }
  group.add(lineFromCoordinates(points.map((p) => [p.x, p.y, p.z]), DRAFT_COLOR));
  return group;
}
