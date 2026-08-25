import { useEffect, useRef, useState } from "react";
import {
  AxesHelper,
  Box3,
  Group,
  type Object3D,
  PerspectiveCamera,
  type Points,
  Raycaster,
  Scene,
  Vector3,
  WebGLRenderer,
} from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, PointColorType, type PointCloudOctree } from "@pnext/three-loader";
import type { PointCloudManifest } from "@hdmap/contracts";
import {
  computeAnchorFocusView,
  computeFrontView,
  computeTopView,
  computeTrajectoryFocusView,
} from "./cameraControls.js";
import { useCameraCommandStore } from "./useCameraCommandStore.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { buildWaypointMarker } from "./WaypointMarker.js";
import { buildChannelDraftPreview, buildChannelMarker } from "./ChannelMarker.js";
import { buildFacilityDraftPreview, buildFacilityMarker } from "./FacilityMarker.js";
import { buildZoneDraftPreview, buildZoneMarker } from "./ZoneMarker.js";
import { buildDockMarker } from "./DockMarker.js";
import { disposeGroupChildren } from "./disposeGroupChildren.js";
import { rayFromClientPoint } from "./pickRay.js";
import { loadStreamingOctree } from "../point-cloud-runtime/loadStreamingOctree.js";
import { loadFlatPointCloud } from "../point-cloud-runtime/loadFlatPointCloud.js";
import { pickGround, type GroundPickResult } from "../point-cloud-runtime/pickGround.js";
import { pickGroundFlat } from "../point-cloud-runtime/pickGroundFlat.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { useEffectiveFeatures } from "../revision-store/useRevisionStore.js";
import { useStreamingStatsStore } from "../point-cloud-runtime/streamingStatsStore.js";

interface SceneCanvasProps {
  manifest: PointCloudManifest;
}

/** manifest.boundingBox 是 [minX,minY,minZ,maxX,maxY,maxZ] 六元组,转成 three.js Box3。 */
function boundingBoxFromManifest(boundingBox: number[]): Box3 {
  const [minX, minY, minZ, maxX, maxY, maxZ] = boundingBox;
  return new Box3(new Vector3(minX, minY, minZ), new Vector3(maxX, maxY, maxZ));
}

/** 每隔多少帧把可见点数/节点数/进度写入 streamingStatsStore 一次,避免 60fps 全量重渲染 StatusBar。 */
const STATS_UPDATE_INTERVAL_FRAMES = 15;

interface View {
  position: { x: number; y: number; z: number };
  target: { x: number; y: number; z: number };
  up: { x: number; y: number; z: number };
}

function findFeatureId(object: Object3D): string | null {
  let current: Object3D | null = object;
  while (current) {
    if (typeof current.userData.featureId === "string") {
      return current.userData.featureId as string;
    }
    current = current.parent;
  }
  return null;
}

/**
 * Three.js 场景/相机/渲染循环的挂载点(M0-4 只读基础 + M1-3a 编辑桥接 + M0-6
 * 流式八叉树 + 整体加载兜底)。点云加载走两条互斥路径,由 manifest.rawPointsUri
 * 是否存在决定(见 asset-worker processAsset.ts 的 FULL_LOAD_MAX_POINTS):
 * 存在时用 `loadFlatPointCloud` 直接下载解析原始 PCD、一次性建成 `THREE.Points`;
 * 不存在时(真正的千万级点云)用 `loadStreamingOctree`(`@pnext/three-loader` 的
 * `loading2` 原生流式加载器)异步加载,每帧调用 potree.updatePointClouds() 驱动
 * LOD 屏幕空间剔除与按需加载/卸载节点。默认视角(打开即用、Home 复位)是俯视
 * (取自 manifest.boundingBox,两条路径通用,不依赖点云本身加载完成)——地图
 * 工程师打开会话首先要看的是平面布局,R 聚焦轨迹,1 切正视(南向北看、高程为
 * 屏幕纵轴)、2 也是俯视(从上往下、北在屏幕上方)——鼠标左键 360 度旋转、
 * 右键平移是 OrbitControls 的默认映射,未做任何
 * 覆盖;滚轮缩放开了 zoomToCursor(沿鼠标指针方向靠近而不是固定包围盒中心),
 * 避免缩放穿过点云实体飞进空区域导致画面"消失"。
 *
 * M1-3a 新增:画布点击在 create-waypoint 工具模式下对点云做贴地拾取(流式八叉树
 * 走 pickGround,整体加载走 pickGroundFlat 的 Raycaster 退化实现),在 select
 * 模式下对 markerGroup 做精确拾取选中已有 WAYPOINT;marker 渲染由第二个
 * useEffect 同步(依赖 revision-store 的有效对象列表与 toolStore 的选中态),
 * 不重建场景/相机/渲染器——重建会丢失用户当前的相机视角。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文。
 * 渲染与点击交互正确性由 Task 9 的 Playwright e2e 覆盖。
 *
 * 安全:本组件不接收也不处理鉴权 token;manifest.potree 里的三个 URI 是服务端
 * 签发的短时预签名 URL,由 loadStreamingOctree 的 getUrl/xhrRequest 钩子直接
 * fetch,不经过 React 状态或持久存储。loadError 仅展示 error.message,不输出
 * 点云内容或令牌。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const markerGroupRef = useRef<Group | null>(null);
  const channelDraftGroupRef = useRef<Group | null>(null);
  const facilityDraftGroupRef = useRef<Group | null>(null);
  const zoneDraftGroupRef = useRef<Group | null>(null);
  const pointCloudRef = useRef<PointCloudOctree | null>(null);
  /** manifest.rawPointsUri 存在时的整体加载路径,见 loadFlatPointCloud.ts。 */
  const flatPointCloudRef = useRef<Points | null>(null);
  /** 把主 useEffect 闭包内的 applyView 暴露给订阅 cameraCommandStore 的 useEffect。 */
  const applyViewRef = useRef<((view: View) => void) | null>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }
    // 在闭包(handleResize/applyView/handleKeyDown/cleanup)中引用时,TypeScript 对
    // function 声明的闭包收窄不稳定,这里用一个内部非空 const 持有引用,避免反复
    // null 检查导致的 TS18047。
    const el: HTMLDivElement = container;

    const scene = new Scene();
    scene.add(new AxesHelper(5));
    scene.add(buildTrajectoryLine(manifest.trajectory));
    const markerGroup = new Group();
    scene.add(markerGroup);
    markerGroupRef.current = markerGroup;

    const channelDraftGroup = new Group();
    scene.add(channelDraftGroup);
    channelDraftGroupRef.current = channelDraftGroup;

    // FACILITY 绘制中预览用独立 group,与 channel 预览同理,不混进 markerGroup
    const facilityDraftGroup = new Group();
    scene.add(facilityDraftGroup);
    facilityDraftGroupRef.current = facilityDraftGroup;

    // ZONE 绘制中预览用独立 group,与 channel/facility 预览同理,不混进 markerGroup
    const zoneDraftGroup = new Group();
    scene.add(zoneDraftGroup);
    zoneDraftGroupRef.current = zoneDraftGroup;

    const camera = new PerspectiveCamera(60, el.clientWidth / el.clientHeight, 0.1, 100_000);

    const rootBoundingBox = boundingBoxFromManifest(manifest.boundingBox);
    // 2026-08-21 用户要求:加载后默认停在俯视角度(平面布局图),不是正视或
    // 对角线复位视角——地图工程师打开会话首先要看的是通道/区域/任务点这类
    // 平面关系,俯视是最直接对应"地图"心智模型的默认视角,正视/复位留给
    // 1/Home 快捷键按需切换。camera.up 必须在 camera.lookAt() 之前设置——
    // Object3D.lookAt() 内部用 this.up 计算朝向,俯视视角看向方向是世界 -Z、
    // up 是世界 +Y,如果不先设 up、还留着 three.js 默认的 (0,1,0),视线方向和
    // up 方向不会退化(两者不共线),但仍需保持"先设 up 再 lookAt"这个固定顺序,
    // 与正视/复位视角的调用方式保持一致,避免调用顺序本身成为隐藏的坑。
    const initialView = computeTopView(rootBoundingBox);
    camera.up.copy(initialView.up);
    camera.position.copy(initialView.position);
    camera.lookAt(initialView.target);

    const renderer = new WebGLRenderer({ antialias: true });
    renderer.setSize(el.clientWidth, el.clientHeight);
    el.appendChild(renderer.domElement);

    // OrbitControls 默认鼠标映射就是左键 360 度旋转(ROTATE)、右键平移(PAN)
    // (three.js 官方默认行为,未显式覆盖),满足"左键转、右键平移"的交互要求,
    // 不需要额外配置。
    //
    // 2026-08-21 排查"放大到某个层级点云就消失"的真实根因:OrbitControls
    // 默认滚轮缩放是沿着"相机→target(包围盒中心)"这条固定连线靠近,而包围盒
    // 中心不一定落在点云实体上(比如 L 形走廊的包围盒中心可能就是一片虚空)——
    // 持续缩放会让相机穿过这个空心目标点、飞到点云背后的空区域,表现上就是
    // "点云突然消失"。zoomToCursor(three.js 内置选项,靠相机投影几何计算,不
    // 依赖场景 raycasting,不需要额外接线)让滚轮缩放改成沿着鼠标指针方向靠近,
    // 用户会自然地朝着自己正在看的实际结构缩放。但实测发现光有 zoomToCursor
    // 还不够:那条"鼠标指向的射线"在数学上无限延伸,不知道点云的真实厚度在
    // 哪,持续滚轮依然会穿过真实表面、飞到结构背后——固定 minDistance 挡不住,
    // 因为它限制的是相机到"虚拟目标点"的距离,而这个目标点本身会跟着射线一起
    // 前移,不代表真实表面位置。
    const MIN_ZOOM_DISTANCE = 0.5;
    // 命中点云表面时,把最小缩放距离收紧到"这次真实命中距离"的一个比例,而不是
    // 只用固定常量——固定常量在数据尺度差异很大的场景下要么形同虚设(常量比
    // 实际结构小很多,挡不住)要么限制太松(常量比结构本身还大)。
    const NEAR_SURFACE_FRACTION = 0.15;
    const zoomRaycaster = new Raycaster();
    // 跟 pickGroundFlat.ts 的贴地拾取阈值同一量级:太小容易在快速滚轮时因为
    // 射线和点的细微偏差漏判,太大又会在稀疏区域误命中远处的点。
    zoomRaycaster.params.Points = { threshold: 0.3 };

    /**
     * 在 OrbitControls 处理每次 wheel 事件之前,先用同一条鼠标射线对当前点云
     * 做一次真实的最近点检测,把 minDistance 动态收紧到"这次实测命中距离"的
     * 一个比例——这样滚轮缩放就不可能滚过真实表面。命中不到时(比如鼠标指向
     * 背景空白)退回固定兜底值。
     *
     * 只对整体加载(flat)模式生效:流式八叉树的 PointCloudOctree 没有可直接
     * 喂给 Three.js Raycaster 的常规 BufferGeometry(几何按需分块流式加载,
     * 官方拾取走 GPU 渲染贴图这条完全不同的路径,见 pickGround.ts 里的
     * pco.pick())——那条路径的拾取是异步 GPU 读回,开销远大于这里用的 CPU 端
     * Raycaster,不适合挂在 wheel 这种高频事件上,留给流式八叉树路径的固定
     * minDistance 兜底行为不变,这是超出本次范围的独立问题。
     */
    function limitZoomToPointCloudSurface(event: WheelEvent) {
      const flatPointCloud = flatPointCloudRef.current;
      if (!flatPointCloud) {
        return;
      }
      const ray = rayFromClientPoint(camera, renderer.domElement, event.clientX, event.clientY);
      zoomRaycaster.set(ray.origin, ray.direction);
      const hits = zoomRaycaster.intersectObject(flatPointCloud, false);
      (window as unknown as { __zoomDebug?: unknown[] }).__zoomDebug ??= [];
      (window as unknown as { __zoomDebug: unknown[] }).__zoomDebug.push({
        hitCount: hits.length,
        hitDistance: hits[0]?.distance ?? null,
        cameraDistToTarget: camera.position.distanceTo(controls.target),
      });
      controls.minDistance =
        hits.length > 0
          ? Math.max(MIN_ZOOM_DISTANCE, hits[0]!.distance * NEAR_SURFACE_FRACTION)
          : MIN_ZOOM_DISTANCE;
    }
    // 必须在第一次 `new OrbitControls(...)`(它自己也会在 renderer.domElement 上
    // 注册 wheel 监听器)之前注册这个监听器——同一个元素、同一个事件阶段(默认
    // 冒泡阶段)下,浏览器按注册顺序依次派发,这样才能保证我们先算出正确的
    // minDistance,OrbitControls 的内部处理器再用这个新值处理同一次滚轮事件。
    renderer.domElement.addEventListener("wheel", limitZoomToPointCloudSurface, {
      passive: true,
    });

    function createControls(): OrbitControls {
      const next = new OrbitControls(camera, renderer.domElement);
      next.enableDamping = true;
      next.zoomToCursor = true;
      next.minDistance = MIN_ZOOM_DISTANCE;
      return next;
    }
    let controls = createControls();
    controls.target.copy(initialView.target);

    function applyView(view: View) {
      // three.js OrbitControls 在构造时把 camera.up 缓存进内部的正交变换矩阵
      // (拍脑袋改 camera.up 之后单纯 controls.update() 不会让新 up 生效,鼠标
      // 拖拽旋转仍会按旧的 up 轴表现)——up 变化时必须重建 controls 实例,
      // 这是切换正视/俯视/复位这几个不同 up 视角时唯一正确的做法。
      const upChanged =
        camera.up.x !== view.up.x || camera.up.y !== view.up.y || camera.up.z !== view.up.z;
      if (upChanged) {
        camera.up.set(view.up.x, view.up.y, view.up.z);
        controls.dispose();
        controls = createControls();
      }
      camera.position.set(view.position.x, view.position.y, view.position.z);
      controls.target.set(view.target.x, view.target.y, view.target.z);
      controls.update();
    }
    applyViewRef.current = applyView;

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Home") {
        applyView(initialView);
      } else if (event.key === "r" || event.key === "R") {
        const trajectoryView = computeTrajectoryFocusView(
          trajectoryPositions(manifest.trajectory),
        );
        if (trajectoryView) {
          applyView(trajectoryView);
        }
      } else if (event.key === "1") {
        applyView(computeFrontView(rootBoundingBox));
      } else if (event.key === "2") {
        applyView(computeTopView(rootBoundingBox));
      } else if (event.key === "Escape") {
        // 按 mode 区分取消哪个 draft,不合并(CHANNEL 稳定性隔离原则)
        const mode = useToolStore.getState().mode;
        if (mode === "create-channel") {
          useToolStore.getState().cancelChannelDraft();
        } else if (mode === "create-facility") {
          useToolStore.getState().cancelFacilityDraft();
        } else if (mode === "create-zone") {
          useToolStore.getState().cancelZoneDraft();
        }
      }
    }
    window.addEventListener("keydown", handleKeyDown);

    const potree = new Potree();
    let disposed = false;
    let frameId: number;

    // 2026-08-20 用真实 GlobalMap.pcd(174 万点)实测对比 TIER IV Vector Map
    // Builder 发现:流式八叉树的 LOD 屏幕空间误差算法在没有手动缩放靠近时只挑
    // 一小部分节点渲染(用 Spector.js + 浏览器控制台把 pointBudget/
    // maxNumNodesLoading 调大几十倍验证过,广角视图下可见点数纹丝不动,排除了
    // 预算/并发限制——这是它为支撑 M0-6 千万级压测目标做的设计取舍,不是 bug)。
    // 对百万级规模的真实园区扫描,直接整体渲染完全在现代 WebGL 能力范围内、
    // 观感远好于流式 LOD。manifest.rawPointsUri 只在点数不超过
    // FULL_LOAD_MAX_POINTS(asset-worker processAsset.ts)时才有值,按它的有无
    // 二选一走"整体加载"或"流式八叉树",互斥,不会同时创建两套点云对象。
    if (manifest.rawPointsUri) {
      loadFlatPointCloud(manifest.rawPointsUri)
        .then(({ points, pointCount }) => {
          if (disposed) {
            return;
          }
          flatPointCloudRef.current = points;
          scene.add(points);
          // 整体加载没有渐进式 LOD,一次性就是最终态,不需要像流式八叉树那样
          // 每帧刷新这几个统计值。
          useStreamingStatsStore.getState().setStats({
            visiblePointCount: pointCount,
            visibleNodeCount: 1,
            progress: 1,
          });
        })
        .catch((error: unknown) => {
          setLoadError(error instanceof Error ? error.message : String(error));
        });
    } else {
      loadStreamingOctree(potree, manifest)
        .then(({ pco, intensityRange }) => {
          if (disposed) {
            return;
          }
          // 2026-08-20 真实黑屏根因:@pnext/three-loader 的 PointCloudMaterial
          // 默认 pointColorType = RGB,按逐顶点颜色属性渲染。但本项目的点云来自
          // LIO-SAM(纯 LiDAR,见 CLAUDE.md),PCD/LAS 里只有 X/Y/Z/Intensity,
          // 从未带 RGB——用 Spector.js 抓帧二分排查证实:点的位置、深度、屏幕空间
          // 点大小(ADAPTIVE)全部正确,唯独把颜色强制换成固定色后点云才可见,
          // 说明就是"颜色属性读到全 0(黑)"这一项在黑屏问题里起决定作用,不是
          // near/far 精度或取景距离(那两处是本次一并发现、值得保留的独立修复,
          // 但不是这次真实测试数据集黑屏的根因)。
          //
          // 按高程(Z)着色曾经试过,但真实点云验证发现:路面/水面这类高度变化很小
          // 但反射率变化很大的区域,高程渐变几乎是一片纯色,看不出车道线、地面纹理
          // 这些编辑时真正需要辨认的细节。改成按 intensity(激光反射率)着色——
          // 这是纯 LiDAR 点云最接近"可读地图"的默认展示方式,TIER IV Vector Map
          // Builder 也是用这个模式。
          //
          // 库的 intensityRange 默认写死 [0, 65000](按 LAS 16 位反射率整量程假设),
          // 但真实数据的反射率往往远小于这个量程——用真实千万级点云实测拉取到的
          // metadata.json 核实过:这份数据 intensity 实际范围只有 [0, 254],用默认
          // 量程算灰度权重 w = intensity/65000,最大值也只有 0.004,全部趋近黑色,
          // 表现上跟点云完全没画出来一模一样。@pnext/three-loader 在解析
          // metadata.json 时已经把每个属性的真实 min/max 存在
          // `pcoGeometry.pointAttributes` 里,直接读出来用,不猜测/硬编码固定量程,
          // 这样才对任意数据集都成立。
          pco.material.pointColorType = PointColorType.INTENSITY;
          if (intensityRange) {
            pco.material.intensityRange = intensityRange;
          }

          pointCloudRef.current = pco;
          scene.add(pco);
        })
        .catch((error: unknown) => {
          setLoadError(error instanceof Error ? error.message : String(error));
        });
    }

    /**
     * create-waypoint/create-channel/create-dock/create-facility/create-zone 五个绘制模式共用的贴地拾取逻辑:按当前加载的
     * 是流式八叉树还是整体加载,分派到 pickGround/pickGroundFlat;都没加载完成时
     * 返回 null(调用方视为"暂不处理,不产生任何提示")。抽成共享函数避免五个
     * 模式分支各自重复一遍这段 if/else。
     */
    function pickGroundAtClientPoint(clientX: number, clientY: number): GroundPickResult | null {
      const ray = rayFromClientPoint(camera, renderer.domElement, clientX, clientY);
      const octreePointCloud = pointCloudRef.current;
      const flatPointCloud = flatPointCloudRef.current;
      if (octreePointCloud) {
        return pickGround(octreePointCloud, renderer, camera, ray);
      }
      if (flatPointCloud) {
        return pickGroundFlat(flatPointCloud, camera, ray);
      }
      return null;
    }

    // OrbitControls 左键拖拽旋转相机结束后,浏览器仍会派发一次原生 click(OrbitControls
    // 不会 preventDefault/stopPropagation 阻止它)——如果不加区分,在多点绘制模式下拖拽
    // 视角会被当成一次落点点击,插入误触顶点。用 mousedown→click 之间的像素位移判定:
    // 位移超过阈值视为拖拽手势,不当作绘制点击处理。CLICK_DRAG_THRESHOLD_PX 取 5,是
    // 常见浏览器/操作系统判定"点击 vs 拖拽"的经验阈值量级,足够容纳手抖但能拦住旋转。
    const CLICK_DRAG_THRESHOLD_PX = 5;
    let mouseDownPosition: { x: number; y: number } | null = null;
    function handleMouseDown(event: MouseEvent) {
      mouseDownPosition = { x: event.clientX, y: event.clientY };
    }
    renderer.domElement.addEventListener("mousedown", handleMouseDown);

    function handleClick(event: MouseEvent) {
      const downPosition = mouseDownPosition;
      mouseDownPosition = null;
      if (downPosition) {
        const dx = event.clientX - downPosition.x;
        const dy = event.clientY - downPosition.y;
        if (Math.hypot(dx, dy) > CLICK_DRAG_THRESHOLD_PX) {
          return;
        }
      }

      const mode = useToolStore.getState().mode;

      if (mode === "create-waypoint") {
        const pick = pickGroundAtClientPoint(event.clientX, event.clientY);
        if (!pick) {
          return;
        }
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().startWaypointDraft(crypto.randomUUID(), pick.position);
        return;
      }

      if (mode === "create-channel") {
        const pick = pickGroundAtClientPoint(event.clientX, event.clientY);
        if (!pick) {
          return;
        }
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().addChannelDraftPoint(pick.position);
        return;
      }

      if (mode === "create-dock") {
        const pick = pickGroundAtClientPoint(event.clientX, event.clientY);
        if (!pick) {
          return;
        }
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().startDockDraft(crypto.randomUUID(), pick.position);
        return;
      }

      // FACILITY 与 CHANNEL 同属 LineString 折线族,交互完全同构(走同一套贴地拾取 +
      // confident 判定),但 draft action 各自独立(CHANNEL 稳定性隔离原则)
      if (mode === "create-facility") {
        const pick = pickGroundAtClientPoint(event.clientX, event.clientY);
        if (!pick) {
          return;
        }
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().addFacilityDraftPoint(pick.position);
        return;
      }

      // ZONE 与 FACILITY/CHANNEL 同属多点折线/多边形族,交互完全同构(走同一套贴地拾取 +
      // confident 判定),但 draft action 各自独立(CHANNEL 稳定性隔离原则)
      if (mode === "create-zone") {
        const pick = pickGroundAtClientPoint(event.clientX, event.clientY);
        if (!pick) {
          return;
        }
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().addZoneDraftPoint(pick.position);
        return;
      }

      const ray = rayFromClientPoint(camera, renderer.domElement, event.clientX, event.clientY);
      const raycaster = new Raycaster();
      raycaster.set(ray.origin, ray.direction);
      const hits = raycaster.intersectObjects(markerGroup.children, true);
      const hitFeatureId = hits.length > 0 ? findFeatureId(hits[0]!.object) : null;
      useToolStore.getState().selectFeature(hitFeatureId);
    }
    renderer.domElement.addEventListener("click", handleClick);

    function handleDblClick() {
      const mode = useToolStore.getState().mode;
      // 用 if/else if 区分,不合并 CHANNEL 与 FACILITY 的 draft action(CHANNEL 稳定性隔离原则)
      if (mode === "create-channel") {
        useToolStore.getState().finishChannelDraft(crypto.randomUUID());
      } else if (mode === "create-facility") {
        useToolStore.getState().finishFacilityDraft(crypto.randomUUID());
      } else if (mode === "create-zone") {
        useToolStore.getState().finishZoneDraft(crypto.randomUUID());
      }
    }
    renderer.domElement.addEventListener("dblclick", handleDblClick);

    let frameCount = 0;
    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();

      // 动态 near/far:固定常量(旧写法 0.1~100_000)在场景尺度较大时会把
      // far/near 比例撑到百万比一,远超 24 位深度缓冲区能表达的精度——
      // 2026-08-20 用真实千万级点云(相机到目标距离约 1.2 万单位)实测复现:
      // 用 Spector.js 抓帧读出 modelViewMatrix,手算全套 MVP 变换,NDC.z 落在
      // 0.999999(几乎贴着远裁剪面),深度量化后被判定为"更远"而被剔除——
      // draw call、顶点数据、shader、uniform 全部正确,画面却是空的,根因就是
      // 这里。让 near/far 跟相机到目标点的实时距离成比例,把 far/near 比例
      // 控制在安全范围内,且随用户缩放持续更新,不只是修正初始视角这一帧。
      const distanceToTarget = camera.position.distanceTo(controls.target);
      const dynamicNear = Math.max(distanceToTarget / 2000, 0.01);
      const dynamicFar = Math.max(distanceToTarget * 20, dynamicNear * 10);
      if (camera.near !== dynamicNear || camera.far !== dynamicFar) {
        camera.near = dynamicNear;
        camera.far = dynamicFar;
        camera.updateProjectionMatrix();
      }

      const pco = pointCloudRef.current;
      if (pco) {
        potree.updatePointClouds([pco], camera, renderer);
        frameCount += 1;
        if (frameCount % STATS_UPDATE_INTERVAL_FRAMES === 0) {
          useStreamingStatsStore.getState().setStats({
            visiblePointCount: pco.numVisiblePoints,
            visibleNodeCount: pco.visibleNodes.length,
            progress: pco.progress,
          });
        }
      }
      // @pnext/three-loader 官方文档/示例(README.md、example/viewer.ts)都在
      // render 前显式调用 renderer.clear()——updatePointClouds() 内部会用
      // renderer 更新可见性纹理等 GPU 状态,不手动 clear 会导致点云渲染路径
      // 输出到一个不会被正确呈现的状态(2026-08-20 用真实点云实测复现:draw
      // call/顶点数据/shader 全部正确,但画面就是空的,加上这行才解决)。
      renderer.clear();
      renderer.render(scene, camera);
    }
    animate();

    function handleResize() {
      camera.aspect = el.clientWidth / el.clientHeight;
      camera.updateProjectionMatrix();
      renderer.setSize(el.clientWidth, el.clientHeight);
    }
    window.addEventListener("resize", handleResize);

    return () => {
      applyViewRef.current = null;
      disposed = true;
      cancelAnimationFrame(frameId);
      window.removeEventListener("resize", handleResize);
      window.removeEventListener("keydown", handleKeyDown);
      renderer.domElement.removeEventListener("mousedown", handleMouseDown);
      renderer.domElement.removeEventListener("click", handleClick);
      renderer.domElement.removeEventListener("dblclick", handleDblClick);
      renderer.domElement.removeEventListener("wheel", limitZoomToPointCloudSurface);
      controls.dispose();
      // marker/绘制中预览 group 的 children 由各自 useEffect 负责在下次重建前
      // dispose,但组件卸载(manifest 切换或整个页面卸载)不会再触发那些
      // useEffect 的下一轮渲染——这里补一次,否则最后一批 marker 的 GPU 资源
      // 永久泄漏。
      disposeGroupChildren(markerGroup);
      disposeGroupChildren(channelDraftGroup);
      disposeGroupChildren(facilityDraftGroup);
      disposeGroupChildren(zoneDraftGroup);
      // 整体加载模式的 geometry/material 是本组件自己 new 出来的(不像流式八叉树
      // 由 @pnext/three-loader 内部管理),不主动 dispose 会在切换 manifest 时
      // 泄漏 GPU 显存。
      flatPointCloudRef.current?.geometry.dispose();
      const flatMaterial = flatPointCloudRef.current?.material;
      if (Array.isArray(flatMaterial)) {
        flatMaterial.forEach((material) => material.dispose());
      } else {
        flatMaterial?.dispose();
      }
      renderer.dispose();
      el.removeChild(renderer.domElement);
      useStreamingStatsStore.getState().reset();
    };
  }, [manifest]);

  // 注意:这里不能写成 useRevisionStore(selectEffectiveFeatures) ——
  // selectEffectiveFeatures 每次调用都会 new Map(...) 再展开出新数组引用,即使底层
  // 数据没变。Zustand 用 Object.is 比较选择器返回值,新引用会导致无限重渲染
  // ("Maximum update depth exceeded")。Task 6(FeatureInspectorPanel.tsx)已经踩过
  // 这个坑,useEffectiveFeatures() 是同一个修复模式提取出的可复用 hook。
  const features = useEffectiveFeatures();
  const selectedFeatureId = useToolStore((state) => state.selectedFeatureId);
  const channelDraftPoints = useToolStore((state) => state.channelDraftPoints);
  const facilityDraftPoints = useToolStore((state) => state.facilityDraftPoints);
  const zoneDraftPoints = useToolStore((state) => state.zoneDraftPoints);

  useEffect(() => {
    const group = markerGroupRef.current;
    if (!group) {
      return;
    }
    disposeGroupChildren(group);
    group.clear();
    for (const feature of features) {
      if (feature.featureType === "WAYPOINT") {
        group.add(buildWaypointMarker(feature, feature.id === selectedFeatureId));
      } else if (feature.featureType === "CHANNEL") {
        group.add(buildChannelMarker(feature, feature.id === selectedFeatureId));
      } else if (feature.featureType === "DOCK") {
        group.add(buildDockMarker(feature, feature.id === selectedFeatureId));
      } else if (feature.featureType === "FACILITY") {
        group.add(buildFacilityMarker(feature, feature.id === selectedFeatureId));
      } else if (feature.featureType === "ZONE") {
        group.add(buildZoneMarker(feature, feature.id === selectedFeatureId));
      }
    }
  }, [features, selectedFeatureId]);

  // 相机聚焦命令:validation-panel 点击问题项 → focusOn → 这里消费。
  // applyView 是主 useEffect 闭包内的函数,通过 applyViewRef 跨 effect 传递。
  // 瞬切(无飞行动画):直接设 camera.position/controls.target,OrbitControls
  // damping 提供轻微平滑(M2-4 设计决策 D3)。
  const focusTarget = useCameraCommandStore((state) => state.focusTarget);
  const clearFocusTarget = useCameraCommandStore((state) => state.clear);
  useEffect(() => {
    if (!focusTarget) {
      return;
    }
    const applyView = applyViewRef.current;
    if (!applyView) {
      return;
    }
    const view = computeAnchorFocusView(focusTarget.anchor);
    applyView(view);
    // 调试钩子(仿 __zoomDebug):供 Playwright e2e 断言相机确实飞到锚点。
    (window as unknown as { __cameraFocusTarget?: unknown }).__cameraFocusTarget =
      focusTarget.anchor;
    // featureId 非空时复用 toolStore 的高亮机制(选中对象 → marker 重建换色)
    if (focusTarget.featureId) {
      useToolStore.getState().selectFeature(focusTarget.featureId);
    }
    clearFocusTarget();
  }, [focusTarget, clearFocusTarget]);

  // 绘制中的 CHANNEL 预览用独立的 group(channelDraftGroupRef,见上方主 useEffect
  // 新增的场景搭建代码),不混进 markerGroup——markerGroup 只承载"已确认对象",
  // 每次因为 features 变化被 group.clear() 重建;绘制中预览的生命周期由
  // channelDraftPoints 独立驱动,混在一起会导致两套更新逻辑互相打断对方的渲染。
  useEffect(() => {
    const group = channelDraftGroupRef.current;
    if (!group) {
      return;
    }
    disposeGroupChildren(group);
    group.clear();
    if (channelDraftPoints && channelDraftPoints.length > 0) {
      group.add(buildChannelDraftPreview(channelDraftPoints));
    }
  }, [channelDraftPoints]);

  // 绘制中的 FACILITY 预览,镜像 channel 预览:独立 group(facilityDraftGroupRef),
  // 不混进 markerGroup,理由同 channel 预览注释。
  useEffect(() => {
    const group = facilityDraftGroupRef.current;
    if (!group) {
      return;
    }
    disposeGroupChildren(group);
    group.clear();
    if (facilityDraftPoints && facilityDraftPoints.length > 0) {
      group.add(buildFacilityDraftPreview(facilityDraftPoints));
    }
  }, [facilityDraftPoints]);

  // 绘制中的 ZONE 预览,镜像 channel/facility 预览:独立 group(zoneDraftGroupRef),
  // 不混进 markerGroup,理由同 channel 预览注释。
  useEffect(() => {
    const group = zoneDraftGroupRef.current;
    if (!group) {
      return;
    }
    disposeGroupChildren(group);
    group.clear();
    if (zoneDraftPoints && zoneDraftPoints.length > 0) {
      group.add(buildZoneDraftPreview(zoneDraftPoints));
    }
  }, [zoneDraftPoints]);

  return (
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
