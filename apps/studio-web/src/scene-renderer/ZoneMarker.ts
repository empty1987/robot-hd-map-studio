import {
  Float32BufferAttribute,
  Group,
  LineLoop,
  LineBasicMaterial,
  Mesh,
  MeshBasicMaterial,
  Shape,
  ShapeGeometry,
  SphereGeometry,
  BufferGeometry,
  DoubleSide,
} from "three";
import type { SemanticFeature } from "@hdmap/contracts";

/** ZONE 区域填充用蓝,与 CHANNEL(绿 0x2f8f4e)/FACILITY(橙 0xb26a00)区分。 */
const FILL_COLOR = 0x3b82f6;
/** 选中态浅蓝,与其它 marker 的选中色保持同一套配色约定。 */
const SELECTED_COLOR = 0x60a5fa;
/** 绘制中预览的颜色,与已确认对象(蓝/绿/橙)、轨迹(黄)都能区分开。 */
const DRAFT_COLOR = 0x00e5ff;
const DRAFT_POINT_RADIUS = 0.2;
/** 半透明填充不透明度,够看见边线又不遮蔽点云。 */
const FILL_OPACITY = 0.25;

/**
 * Polygon 几何:coordinates 是"环的数组",coordinates[0] 为外环。
 * 外环是 [x,y,z][] 的闭合折线(首尾点通常重复)。
 */
interface ZoneGeometry {
  coordinates: [number, number, number][][];
}

interface DraftPoint {
  x: number;
  y: number;
  z: number;
}

/**
 * 用外环坐标构造闭合边线(LineLoop)。LineLoop 会自动把最后一个点连回第一个点,
 * 因此即使外环首尾不重复也能闭合。坐标拷贝到新数组,不 mutate 传入参数。
 *
 * 注:GeoJSON 约定外环首尾点重复,传入完整 ring 时末点与首点重合会产生一段零长度
 * 线段——LineLoop 渲染无副作用(不报错、不可见),且 buildZoneMarker 的 Shape 构造
 * 需要完整闭合环,故此处不裁尾点。
 */
function lineLoopFromRing(
  coordinates: [number, number, number][],
  color: number,
): LineLoop {
  const positions = new Float32Array(coordinates.length * 3);
  coordinates.forEach(([x, y, z], index) => {
    positions[index * 3] = x;
    positions[index * 3 + 1] = y;
    positions[index * 3 + 2] = z;
  });
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));
  return new LineLoop(geometry, new LineBasicMaterial({ color }));
}

/**
 * ZONE 区域 marker:Polygon 外环构造半透明填充面(THREE.Shape + ShapeGeometry
 * 在 x-y 平面三角化,z 统一作为 mesh.position.z)+ 闭合边线(LineLoop)。
 *
 * 与 FacilityMarker 一样,本片只验证协议闭环,不追求写实模型(不做高度拉伸/
 * 纹理)。group.userData.featureId 供 SceneCanvas 的 Raycaster 拾取命中后回查
 * featureId。children 顺序固定:[0]=填充面 Mesh,[1]=边线 LineLoop,测试与
 * 拾取遍历均依赖该顺序。
 */
export function buildZoneMarker(feature: SemanticFeature, selected: boolean): Group {
  const geometry = feature.geometry as unknown as ZoneGeometry;
  const ring = geometry.coordinates[0];
  const color = selected ? SELECTED_COLOR : FILL_COLOR;

  // 外环 [x,y,z] 投到 2D Shape(x,y),z 取首点作为整面高程(本片外环共面)
  const shape = new Shape();
  const first = ring[0];
  shape.moveTo(first[0], first[1]);
  for (let i = 1; i < ring.length; i += 1) {
    const [x, y] = ring[i];
    shape.lineTo(x, y);
  }
  const fillGeometry = new ShapeGeometry(shape);
  const fillMesh = new Mesh(
    fillGeometry,
    new MeshBasicMaterial({
      color,
      transparent: true,
      opacity: FILL_OPACITY,
      side: DoubleSide, // 双面渲染,避免法向反方向不可见
    }),
  );
  fillMesh.position.z = first[2];

  const edge = lineLoopFromRing(ring, color);

  const group = new Group();
  group.add(fillMesh);
  group.add(edge);
  group.userData.featureId = feature.id;
  return group;
}

/**
 * 绘制中的区域预览:0 个点返回空 group;1 个点画小球占位(此时还不构成多边形,
 * 用户需要看到自己点下的第一个落点在哪);>=2 个点画闭合折线(LineLoop)预览外环。
 * 不设 userData.featureId——预览不是已确认对象,不参与点击拾取选中。
 */
export function buildZoneDraftPreview(points: DraftPoint[]): Group {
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
  group.add(
    lineLoopFromRing(points.map((p) => [p.x, p.y, p.z] as [number, number, number]), DRAFT_COLOR),
  );
  return group;
}
