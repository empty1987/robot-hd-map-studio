import { AdditiveBlending, BufferAttribute, BufferGeometry, Points, PointsMaterial } from "three";
import { parsePcdPoints } from "./parsePcdPoints.js";

export interface FlatPointCloud {
  points: Points;
  pointCount: number;
}

/** 屏幕空间固定像素大小(不随距离衰减),对应之前调试时验证过可见的固定点大小。 */
const FLAT_POINT_SIZE_PX = 2;
/** 没有 intensity 字段时的兜底颜色(浅灰,不是黑色,避免和背景融在一起)。 */
const FALLBACK_COLOR = 0xaaaaaa;
/**
 * 单点不透明度(配合叠加混合 AdditiveBlending)。2026-08-21 用户反馈"密集区域
 * 应该更亮、放大看单点应该接近本色"——原理:AdditiveBlending 下屏幕上同一
 * 像素被多个点覆盖时颜色按比例相加(叠加饱和到 1),缩放拉近后单点在屏幕上
 * 分散、重叠变少,自然趋近于单点本身的灰度值,不需要额外按距离动态调整。
 *
 * 2026-08-21 第一版取 0.3,实测(对照 TIER IV Vector Map Builder 截图)发现
 * 常规编辑距离下路面这类中等密度区域已经饱和成大片纯白,丢失了参考图里能看清
 * 路面纹理、停车线这类细节的层次感——0.3 对这份 174 万点数据下常见的局部重叠
 * 数量来说依然太容易叠满。下调到 0.12,让"多几个点重叠才明显提亮"这件事
 * 需要更多次真正的重叠,大多数中等密度区域保留灰度层次,只有真正密集的核心
 * 区域(如参考图里的标线本身)才会亮起来。
 */
const POINT_OPACITY = 0.12;

/**
 * manifest.rawPointsUri 存在时(点数不超过 FULL_LOAD_MAX_POINTS,见 asset-worker
 * processAsset.ts)的整体加载路径:直接下载原始 PCD、解析、一次性建成
 * `THREE.Points`。不经过 PotreeConverter 的流式八叉树,因此没有 LOD/按需加载,
 * 也就不会出现流式八叉树在广角视图下只挑一小部分节点渲染、看起来比源数据稀疏
 * 很多的问题(2026-08-20 用真实 GlobalMap.pcd 实测对比 TIER IV Vector Map
 * Builder 发现的现象——见 SceneCanvas.tsx FULL_LOAD_MAX_POINTS 的注释)。
 */
export async function loadFlatPointCloud(rawPointsUri: string): Promise<FlatPointCloud> {
  const response = await fetch(rawPointsUri);
  if (!response.ok) {
    throw new Error(`下载原始点云失败: HTTP ${response.status}`);
  }
  const buffer = await response.arrayBuffer();
  const parsed = parsePcdPoints(buffer);

  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new BufferAttribute(parsed.positions, 3));

  const hasIntensity = parsed.intensity !== null;
  if (parsed.intensity) {
    geometry.setAttribute("color", new BufferAttribute(intensityToGrayscale(parsed.intensity), 3));
  }

  const material = new PointsMaterial({
    size: FLAT_POINT_SIZE_PX,
    sizeAttenuation: false,
    vertexColors: hasIntensity,
    color: hasIntensity ? 0xffffff : FALLBACK_COLOR,
    transparent: true,
    opacity: POINT_OPACITY,
    blending: AdditiveBlending,
    // 叠加混合下多个点按绘制顺序写深度会造成后绘制的点错误遮挡先绘制的点
    // (虽然颜色是叠加的,深度测试仍是常规的),关掉深度写入让所有点都参与颜色
    // 叠加而不是互相遮挡——点云本身没有需要靠深度排序的不透明表面。
    depthWrite: false,
  });

  const points = new Points(geometry, material);
  return { points, pointCount: parsed.pointCount };
}

/**
 * 归一化时裁掉的最暗/最亮两端百分比。2026-08-21 用真实 GlobalMap.pcd 实测发现:
 * 直接用全局 min/max 线性归一化时,整体画面明显偏暗——统计过这份数据的真实
 * intensity 分布,中位数只有 26.5,但存在少量离群高值把 max 拉到 249.77
 * (max 是 p50 的近 10 倍),线性映射下中位数的点只分到约 0.11 的灰度,95% 的点
 * 都在 0.33 以下。这不是"数据本身就很暗",是几个离群值把主体数据的可见范围
 * 压缩到了很窄的一段——点云强度可视化的常见做法是按百分位裁剪
 * (percentile clipping / histogram stretch)忽略离群值,把主体数据的范围拉满,
 * 而不是用极值 min/max。
 */
const INTENSITY_CLIP_PERCENTILE = 0.02;

/**
 * intensity 原始值域因数据源不同差异很大(见 SceneCanvas.tsx 里流式八叉树那边
 * intensityRange 踩过的坑:不能假设固定量程),这里按本次实际数据的分布做
 * 百分位裁剪后归一化成灰度,而不是直接用全局 min/max(会被离群值压暗主体数据,
 * 见上面 INTENSITY_CLIP_PERCENTILE 的说明)。
 */
export function intensityToGrayscale(intensity: Float32Array): Float32Array {
  const sorted = Float32Array.from(intensity).sort();
  const lowIndex = Math.floor(sorted.length * INTENSITY_CLIP_PERCENTILE);
  const highIndex = Math.min(
    sorted.length - 1,
    Math.ceil(sorted.length * (1 - INTENSITY_CLIP_PERCENTILE)),
  );
  const low = sorted[lowIndex]!;
  const high = sorted[highIndex]!;
  const range = high - low || 1;

  const colors = new Float32Array(intensity.length * 3);
  for (let i = 0; i < intensity.length; i += 1) {
    const gray = Math.min(1, Math.max(0, (intensity[i]! - low) / range));
    colors[i * 3] = gray;
    colors[i * 3 + 1] = gray;
    colors[i * 3 + 2] = gray;
  }
  return colors;
}
