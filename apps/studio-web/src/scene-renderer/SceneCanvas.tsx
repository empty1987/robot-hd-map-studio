import { useEffect, useRef, useState } from "react";
import { AxesHelper, PerspectiveCamera, Scene, WebGLRenderer } from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView } from "./cameraControls.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
}

/**
 * Three.js 场景/相机/渲染循环的挂载点。点云用 Task 7 的编排逻辑异步加载,
 * 每帧调用 potree.updatePointClouds() 驱动视锥剔除与可见性调度(单层八叉树下
 * 主要价值是相机外的 chunk 不进入渲染管线,而不是多级 LOD 切换)。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文,
 * 与 PointCloudOctree 构造需要真实 Canvas 2D 上下文是同一类限制。渲染正确性
 * 由 Task 9 的手动冒烟验证与 Task 11 的 Playwright e2e 覆盖。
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
    // 在闭包(handleResize/cleanup)中引用时,TypeScript 对 function 声明
    // 的闭包收窄不稳定,这里用一个内部非空 const 持有引用,避免反复 null 检查。
    const el: HTMLDivElement = container;

    const scene = new Scene();
    scene.add(new AxesHelper(5));

    const camera = new PerspectiveCamera(
      60,
      el.clientWidth / el.clientHeight,
      0.1,
      100_000,
    );

    // 用 manifest 的根包围盒计算初始复位视角,让相机一开始就对准点云。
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

    const potree = new Potree();
    let pointCloud: PointCloudOctree | null = null;
    let disposed = false;
    let frameId: number;

    // 异步加载点云八叉树;加载完成前场景只有 AxesHelper,渲染循环已启动。
    // 若组件在加载完成前卸载(disposed=true),丢弃结果不再挂到 scene 上。
    loadPointCloudOctree(manifest)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloud = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        // loadPointCloudOctree 抛出的是底层错误(非 ApiClientError),
        // 直接取 message 展示;不输出点云内容或令牌。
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
      controls.dispose();
      renderer.dispose();
      el.removeChild(renderer.domElement);
    };
  }, [manifest]);

  return (
    <div
      ref={containerRef}
      data-testid="scene-canvas"
      style={{ width: "100%", height: "100%" }}
    >
      {loadError ? (
        <div role="alert">点云加载失败:{loadError}</div>
      ) : null}
    </div>
  );
}
