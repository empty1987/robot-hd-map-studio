import { Box3, BufferGeometry, Float32BufferAttribute } from "three";
import {
  Potree,
  PointCloudOctree,
  PointCloudOctreeGeometry,
  PointCloudOctreeGeometryNode,
} from "@pnext/three-loader";

/** 单个八叉树叶子节点的输入描述:一个 chunk 的包围盒与已加载到内存的坐标数据。 */
export interface OctreeLeafInput {
  id: string;
  boundingBox: Box3;
  /** x,y,z 交错排列的坐标,与 M0-3 chunk 二进制格式一致。 */
  positions: Float32Array;
}

interface LoaderStub {
  version: string;
  boundingBox: Box3;
  scale: number;
  xhrRequest: () => Promise<Response>;
  dispose: () => void;
  load: () => Promise<void>;
}

/**
 * 手工搭建一棵单层八叉树几何结构(PointCloudOctreeGeometry + 若干叶子节点)。
 *
 * @pnext/three-loader 的公开入口 Potree.loadPointCloud() 走 cloud.js 文件解析,
 * 本函数完全绕开该文件格式:直接构造库导出的公开几何/节点类,每个叶子节点的
 * geometry 直接赋值为我们自己从 Float32Array 构建的 BufferGeometry 并标记为
 * 已加载,从而不触发该库的网络加载层。
 *
 * BinaryLoader 类不在包的公开导出中(仅类型声明可见,运行时打包产物不导出),
 * 用鸭子类型占位对象代替——编译后的 JS 没有运行时类型检查,占位对象只要具备
 * 构造函数实际读取的字段即可。占位对象的 xhrRequest/load 主动抛错,一旦真的
 * 被调用会让调用方立刻发现异常,而不是静默发出网络请求。
 */
export function buildOctreeGeometry(
  rootBoundingBox: Box3,
  leaves: OctreeLeafInput[],
): PointCloudOctreeGeometry {
  if (leaves.length === 0) {
    throw new Error("buildOctreeGeometry: leaves 不能为空数组");
  }
  // PointCloudOctreeGeometryNode.children 是库内部固定的 8 槽数组(真八叉树每个
  // 节点最多 8 个子节点),超出部分无法在单层里放下——调用方(Task 7 的
  // octreeAdapter)需要自行做多层分组,这里直接拒绝而不是静默丢弃/覆盖数据。
  if (leaves.length > 8) {
    throw new Error(
      `buildOctreeGeometry: 单层最多支持 8 个子节点,收到 ${leaves.length} 个;超出部分需要上游做多层分组`,
    );
  }

  const loaderStub = createLoaderStub(rootBoundingBox);
  const pcoGeometry = new PointCloudOctreeGeometry(
    loaderStub as unknown as ConstructorParameters<typeof PointCloudOctreeGeometry>[0],
    rootBoundingBox,
    rootBoundingBox.clone(),
    rootBoundingBox.min.clone(),
    loaderStub.xhrRequest,
  );

  const rootNode = new PointCloudOctreeGeometryNode("r", pcoGeometry, rootBoundingBox);
  rootNode.loaded = true;
  rootNode.numPoints = 0;
  rootNode.geometry = new BufferGeometry();
  pcoGeometry.root = rootNode;
  pcoGeometry.nodes["r"] = rootNode;

  leaves.forEach((leaf, octantIndex) => {
    const childNode = new PointCloudOctreeGeometryNode(leaf.id, pcoGeometry, leaf.boundingBox);
    // 库的构造函数按 leaf.id 最后一个字符解析八分体槽位(parseInt(name.at(-1))),
    // 我们的 chunk id(如 "chunk-0-0")不保证落在合法的 [0,7] 范围、也不保证
    // 互不相同——直接用循环下标覆盖,确保每个叶子都能被 addChild/遍历发现。
    childNode.index = octantIndex;
    childNode.loaded = true;
    childNode.numPoints = leaf.positions.length / 3;
    childNode.geometry = buildLeafGeometry(leaf.positions);
    childNode.parent = rootNode;
    rootNode.addChild(childNode);
    pcoGeometry.nodes[leaf.id] = childNode;
  });

  return pcoGeometry;
}

/**
 * 在 buildOctreeGeometry 基础上包一层 PointCloudOctree(Three.js Object3D)。
 *
 * PointCloudOctree 的构造函数会初始化材质并生成渐变/分类查找纹理,需要真实的
 * Canvas 2D 上下文——jsdom 环境下 getContext() 返回 null 会导致构造失败,这部分
 * 只能在真实浏览器(见 e2e/potree-spike.spec.ts)验证,不写 Vitest 用例。
 */
export function buildPointCloudOctree(
  rootBoundingBox: Box3,
  leaves: OctreeLeafInput[],
): PointCloudOctree {
  const pcoGeometry = buildOctreeGeometry(rootBoundingBox, leaves);
  const potree = new Potree();
  const pointCloud = new PointCloudOctree(potree, pcoGeometry);

  // @pnext/three-loader 默认 minNodePixelSize=200:节点包围球投影到屏幕上
  // 的半径小于 200px 就被 Potree.updatePointClouds 直接跳过渲染(真实多分辨率
  // 八叉树里,这是"这一级太小,该显示更精细的子级"的正常 LOD 剔除逻辑)。我们
  // 这里手搭的是单层八叉树,每个叶子(chunk)都是唯一、不可再细分的最终数据,
  // 没有更精细的子级可以顶上——一旦某个 chunk 在当前相机距离下投影小于 200px
  // (对于覆盖整个点云范围的相机视角,几乎总会发生),它就会被静默跳过、完全
  // 不渲染,而不报任何错误。这里关掉这条剔除逻辑,保证所有已加载的 chunk
  // 始终可见。
  pointCloud.minNodePixelSize = 0;

  return pointCloud;
}

function buildLeafGeometry(positions: Float32Array): BufferGeometry {
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));
  return geometry;
}

/**
 * 构造鸭子类型的 BinaryLoader 占位对象。
 *
 * 注意字段形状不完全匹配:真实 BinaryLoader.version 是 Version 类实例(带
 * equalOrHigher() 方法),这里只填了裸字符串。当前调用路径(构造 +
 * updatePointClouds + render)不会读取 version.equalOrHigher()——该方法只出现在
 * node.load()/getUrl()/hierarchy 解析路径上,而这些路径都因所有节点已标记
 * loaded=true 被 canLoad() 短路。但由于占位对象通过 as unknown 断言传入,
 * TypeScript 编译期拦截不到形状不符;后续若有调用方触发了任何 hierarchy/加载
 * 相关代码路径,会在运行时抛 "equalOrHigher is not a function"。
 */
function createLoaderStub(boundingBox: Box3): LoaderStub {
  return {
    version: "1.8",
    boundingBox,
    scale: 0.001,
    xhrRequest: () => {
      throw new Error(
        "buildOctreeGeometry: 不应触发网络请求(所有节点应已预加载 geometry)",
      );
    },
    dispose: () => {},
    load: () => {
      throw new Error(
        "buildOctreeGeometry: loaderStub.load() 不应被调用(节点已标记 loaded)",
      );
    },
  };
}
