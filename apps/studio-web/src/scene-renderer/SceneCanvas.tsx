import { useEffect, useRef, useState } from "react";
import { AxesHelper, PerspectiveCamera, Scene, WebGLRenderer } from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
}

interface View {
  position: { x: number; y: number; z: number };
  target: { x: number; y: number; z: number };
}

/**
 * Three.js 场景/相机/渲染循环的挂载点。点云用 Task 7 的编排逻辑异步加载,
 * 每帧调用 potree.updatePointClouds() 驱动视锥剔除与可见性调度。Home 复位到
 * 点云整体包围盒视角,R 聚焦轨迹——都是相机参数切换,不修改任何对象坐标。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文。
 * 渲染正确性由 Task 9 的手动冒烟验证与 Task 11 的 Playwright e2e 覆盖。
 *
 * 安全:本组件不接收也不处理鉴权 token;manifest 中的 chunk.uri 是服务端签发的
 * 短时预签名 URL,由底层 chunkLoader 直接 fetch,不经过 React 状态或持久存储。
 * loadError 仅展示 error.message,不输出点云内容或令牌。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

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

    const camera = new PerspectiveCamera(
      60,
      el.clientWidth / el.clientHeight,
      0.1,
      100_000,
    );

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
    let pointCloud: PointCloudOctree | null = null;
    let disposed = false;
    let frameId: number;

    loadPointCloudOctree(manifest)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloud = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        setLoadError(error instanceof Error ? error.message : String(error));
      });

    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();
      if (pointCloud) {
        potree.updatePointClouds([pointCloud], camera, renderer);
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
      controls.dispose();
      renderer.dispose();
      el.removeChild(renderer.domElement);
    };
  }, [manifest]);

  return (
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
