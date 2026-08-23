import { Box3, Vector3 } from "three";

/** 与 SceneCanvas.tsx 里 `new PerspectiveCamera(60, ...)` 保持一致。 */
const DEFAULT_VERTICAL_FOV_DEGREES = 60;
/** >1 留一点边距,避免包围盒最远角贴着视锥边缘被裁掉。 */
const FIT_MARGIN_FACTOR = 1.2;

/**
 * 计算"复位"视角:相机沿包围盒对角线方向后退,看向包围盒中心,后退距离
 * 按包围球半径 + 相机垂直视场角算,保证整个包围盒稳定落在视野内。
 * 不修改任何 Object3D,只返回坐标,方便单测;调用方(SceneCanvas)负责真正
 * 把结果应用到 camera/controls 上。
 *
 * 2026-08-20 用真实千万级点云实测发现的真实 bug:旧实现把"沿对角线方向
 * 偏移的距离"直接设成 `包围盒最大边长 * 1.5`,但相机与目标之间的真实
 * 直线距离是这个偏移量的 sqrt(3) 倍,而"物体在视野里占多大"取决于
 * "包围盒的空间对角线半长(包围球半径) / 真实距离"这个比值,不是简单的
 * "边长/偏移量"。旧公式算出来的视野张角只有设计意图的一半左右,导致点云
 * 只占屏幕中心一小块(用 Spector.js 抓帧、手算真实 NDC 坐标验证:即便是
 * 空间上相距数千米的两个点,投影后 NDC 仍挤在 ±0.3~0.4 范围内,远没有
 * 填满 ±1 的视锥)——这跟同一次调试里发现的 near/far 深度精度问题是两个
 * 独立的根因,都必须修。
 */
/**
 * `up` 是必填字段,不是可选设置——three.js OrbitControls 在构造时把
 * `camera.up` 缓存进内部的正交变换矩阵,之后单纯修改 `camera.up` 不会让它生效
 * (SceneCanvas.tsx 的 applyView 需要靠比较 up 是否变化来决定要不要重建
 * OrbitControls 实例),每个视角必须明确给出自己的 up,不能通过"不设置"来
 * 隐式复用调用方当前状态,否则调用方无法判断该不该重建。
 */
export interface CameraView {
  position: Vector3;
  target: Vector3;
  up: Vector3;
}

/** three.js PerspectiveCamera 的默认 up 方向,复位/轨迹聚焦视角使用这个。 */
const DEFAULT_UP = new Vector3(0, 1, 0);

/**
 * 沿给定方向从包围盒中心后退到能完整框住整个包围球的距离,是 computeResetView/
 * computeFrontView/computeTopView 共用的取景几何——三者只是方向向量和(是否显式
 * 指定)up 向量不同。
 */
function fitViewAlongDirection(
  boundingBox: Box3,
  direction: Vector3,
  verticalFovDegrees: number,
): { position: Vector3; target: Vector3 } {
  const center = boundingBox.getCenter(new Vector3());
  const size = boundingBox.getSize(new Vector3());
  // 包围球半径 = 空间对角线半长;下限 1 避免退化(零厚度平面)导致半径为 0、
  // 相机贴到目标点上。
  const boundingRadius = Math.max(size.length() / 2, 1);
  const halfFovRad = (verticalFovDegrees / 2) * (Math.PI / 180);
  // 让包围球恰好内切于视锥(取垂直半视场角):distance = radius / sin(halfFov),
  // 这是"把一个球完整框进给定张角"的标准几何关系。
  const distance = (boundingRadius / Math.sin(halfFovRad)) * FIT_MARGIN_FACTOR;

  return {
    position: center.clone().addScaledVector(direction, distance),
    target: center,
  };
}

export function computeResetView(
  boundingBox: Box3,
  verticalFovDegrees: number = DEFAULT_VERTICAL_FOV_DEGREES,
): CameraView {
  return {
    ...fitViewAlongDirection(boundingBox, new Vector3(1, 1, 1).normalize(), verticalFovDegrees),
    up: DEFAULT_UP.clone(),
  };
}

/**
 * 正视:相机沿 -Y 方向后退(南向北看),屏幕"上"方向显式设为世界 +Z——本仓库
 * 点云来自 EPSG:4547 投影坐标系,X/Y 是水平方向,Z 是高程(2026-08-20 用真实
 * GlobalMap.pcd 验证过:Z 范围仅约 32m,远小于 X/Y 的数百米,与高程语义吻合)。
 * 复位视角(computeResetView)沿对角线看、不显式设 up,三个轴视觉权重相近;
 * 正视需要让高程在屏幕上表现为真正的"垂直方向",必须显式把 up 设成世界 Z,
 * 否则 Three.js 默认 camera.up=(0,1,0) 会把水平方向的世界 Y 误当成屏幕垂直方向。
 */
export function computeFrontView(
  boundingBox: Box3,
  verticalFovDegrees: number = DEFAULT_VERTICAL_FOV_DEGREES,
): CameraView {
  return {
    ...fitViewAlongDirection(boundingBox, new Vector3(0, -1, 0), verticalFovDegrees),
    up: new Vector3(0, 0, 1),
  };
}

/**
 * 俯视:相机沿 +Z(高程轴)后退,从正上方向下看,屏幕"上"方向设为世界 +Y,
 * 呈现"北上"的地图视角,方便查看通道/区域/任务点这类平面布局关系。
 */
export function computeTopView(
  boundingBox: Box3,
  verticalFovDegrees: number = DEFAULT_VERTICAL_FOV_DEGREES,
): CameraView {
  return {
    ...fitViewAlongDirection(boundingBox, new Vector3(0, 0, 1), verticalFovDegrees),
    up: new Vector3(0, 1, 0),
  };
}

/**
 * 聚焦轨迹(对应 R 快捷键):相机看向轨迹包围盒中心,复用 computeResetView 的
 * 取景逻辑,入参是轨迹关键帧坐标而不是点云包围盒。空轨迹返回 null,调用方
 * 应保持当前视角不变。
 */
export function computeTrajectoryFocusView(
  positions: [number, number, number][],
): CameraView | null {
  if (positions.length === 0) {
    return null;
  }

  const box = new Box3();
  for (const [x, y, z] of positions) {
    box.expandByPoint(new Vector3(x, y, z));
  }

  return computeResetView(box);
}

/**
 * 聚焦单个三维锚点(校验问题"点击定位"用):把锚点当作只有一个点的"轨迹",
 * 复用 computeTrajectoryFocusView 的 Box3 取景——单点时 Box3 退化为零体积点,
 * fitViewAlongDirection 内部 boundingRadius 下限 1 保证相机退到合理距离,
 * 不会贴到目标点上。
 *
 * 用结构类型 {x,y,z} 而非直接依赖 contracts 的 ValidationIssueAnchor,
 * 让 cameraControls 保持只依赖 three.js,不耦合契约层。
 */
export function computeAnchorFocusView(anchor: {
  x: number;
  y: number;
  z: number;
}): CameraView {
  const view = computeTrajectoryFocusView([[anchor.x, anchor.y, anchor.z]]);
  // 单点输入非空,computeTrajectoryFocusView 仅对空数组返回 null。
  // 防御性兜底:理论上不到达,保持返回类型非空。
  if (!view) {
    throw new Error("computeAnchorFocusView: 单点输入不应产生 null 视角");
  }
  return view;
}
