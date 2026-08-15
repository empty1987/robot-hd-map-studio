import { useEffect, useRef, useState } from "react";
import {
  AxesHelper,
  Group,
  type Object3D,
  PerspectiveCamera,
  Raycaster,
  Scene,
  WebGLRenderer,
} from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { buildWaypointMarker } from "./WaypointMarker.js";
import { rayFromClientPoint } from "./pickRay.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";
import { pickGround } from "../point-cloud-runtime/pickGround.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { useEffectiveFeatures } from "../revision-store/useRevisionStore.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
}

interface View {
  position: { x: number; y: number; z: number };
  target: { x: number; y: number; z: number };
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
 * Three.js 场景/相机/渲染循环的挂载点(M0-4 只读基础 + M1-3a 编辑桥接)。
 * 点云用 Task 7(M0-4)的编排逻辑异步加载,每帧调用 potree.updatePointClouds()
 * 驱动视锥剔除与可见性调度。Home 复位到点云整体包围盒视角,R 聚焦轨迹。
 *
 * M1-3a 新增:画布点击在 create-waypoint 工具模式下对点云做贴地拾取
 * (pickGround),在 select 模式下对 markerGroup 做精确拾取选中已有 WAYPOINT;
 * marker 渲染由第二个 useEffect 同步(依赖 revision-store 的有效对象列表与
 * toolStore 的选中态),不重建场景/相机/渲染器——重建会丢失用户当前的相机视角。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文。
 * 渲染与点击交互正确性由 Task 9 的 Playwright e2e 覆盖。
 *
 * 安全:本组件不接收也不处理鉴权 token;manifest 中的 chunk.uri 是服务端签发的
 * 短时预签名 URL,由底层 chunkLoader 直接 fetch,不经过 React 状态或持久存储。
 * loadError 仅展示 error.message,不输出点云内容或令牌。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const markerGroupRef = useRef<Group | null>(null);
  const pointCloudRef = useRef<PointCloudOctree | null>(null);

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

    const camera = new PerspectiveCamera(60, el.clientWidth / el.clientHeight, 0.1, 100_000);

    const { rootBoundingBox } = planOctree(manifest);
    const initialView = computeResetView(rootBoundingBox);
    camera.position.copy(initialView.position);
    camera.lookAt(initialView.target);

    const renderer = new WebGLRenderer({ antialias: true });
    renderer.setSize(el.clientWidth, el.clientHeight);
    el.appendChild(renderer.domElement);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.target.copy(initialView.target);
    controls.enableDamping = true;

    function applyView(view: View) {
      camera.position.set(view.position.x, view.position.y, view.position.z);
      controls.target.set(view.target.x, view.target.y, view.target.z);
      controls.update();
    }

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
      }
    }
    window.addEventListener("keydown", handleKeyDown);

    const potree = new Potree();
    let disposed = false;
    let frameId: number;

    loadPointCloudOctree(manifest)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloudRef.current = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        setLoadError(error instanceof Error ? error.message : String(error));
      });

    function handleClick(event: MouseEvent) {
      const mode = useToolStore.getState().mode;
      const ray = rayFromClientPoint(camera, renderer.domElement, event.clientX, event.clientY);

      if (mode === "create-waypoint") {
        const pointCloud = pointCloudRef.current;
        if (!pointCloud) {
          return;
        }
        const pick = pickGround(pointCloud, renderer, camera, ray);
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().startDraft({
          featureId: crypto.randomUUID(),
          position: pick.position,
        });
        return;
      }

      const raycaster = new Raycaster();
      raycaster.set(ray.origin, ray.direction);
      const hits = raycaster.intersectObjects(markerGroup.children, true);
      const hitFeatureId = hits.length > 0 ? findFeatureId(hits[0]!.object) : null;
      useToolStore.getState().selectFeature(hitFeatureId);
    }
    renderer.domElement.addEventListener("click", handleClick);

    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();
      if (pointCloudRef.current) {
        potree.updatePointClouds([pointCloudRef.current], camera, renderer);
      }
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
      disposed = true;
      cancelAnimationFrame(frameId);
      window.removeEventListener("resize", handleResize);
      window.removeEventListener("keydown", handleKeyDown);
      renderer.domElement.removeEventListener("click", handleClick);
      controls.dispose();
      renderer.dispose();
      el.removeChild(renderer.domElement);
    };
  }, [manifest]);

  // 注意:这里不能写成 useRevisionStore(selectEffectiveFeatures) ——
  // selectEffectiveFeatures 每次调用都会 new Map(...) 再展开出新数组引用,即使底层
  // 数据没变。Zustand 用 Object.is 比较选择器返回值,新引用会导致无限重渲染
  // ("Maximum update depth exceeded")。Task 6(FeatureInspectorPanel.tsx)已经踩过
  // 这个坑,useEffectiveFeatures() 是同一个修复模式提取出的可复用 hook。
  const features = useEffectiveFeatures();
  const selectedFeatureId = useToolStore((state) => state.selectedFeatureId);

  useEffect(() => {
    const group = markerGroupRef.current;
    if (!group) {
      return;
    }
    group.clear();
    for (const feature of features) {
      if (feature.featureType !== "WAYPOINT") {
        continue;
      }
      group.add(buildWaypointMarker(feature, feature.id === selectedFeatureId));
    }
  }, [features, selectedFeatureId]);

  return (
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
