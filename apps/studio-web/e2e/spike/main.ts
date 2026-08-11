import { Box3, PerspectiveCamera, Scene, Vector3, WebGLRenderer } from "three";
import { buildPointCloudOctree } from "../../src/point-cloud-runtime/buildPointCloudOctree.js";

declare global {
  interface Window {
    __spikeResult?: {
      constructed: boolean;
      numVisiblePoints: number;
      error: string | null;
    };
  }
}

async function run() {
  try {
    const canvas = document.getElementById("spike-canvas") as HTMLCanvasElement;
    const renderer = new WebGLRenderer({ canvas });
    renderer.setSize(400, 300);

    const scene = new Scene();
    const camera = new PerspectiveCamera(60, 400 / 300, 0.1, 1000);
    camera.position.set(5, 5, 20);
    camera.lookAt(5, 5, 5);

    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const positions = new Float32Array([1, 1, 1, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5, 5, 5]);
    const pco = buildPointCloudOctree(rootBoundingBox, [
      { id: "chunk-0-0", boundingBox: rootBoundingBox.clone(), positions },
    ]);
    pco.material.size = 2.0;
    // minNodePixelSize 默认是 200:节点包围球在屏幕上的投影半径(像素)低于此值时,
    // updateChildVisibility 会跳过该节点,不将其加入可见队列。演示场景里叶子节点的
    // 包围盒较大、相机距离较远,实测投影半径 ~150px,达不到默认阈值,导致
    // numVisiblePoints 恒为 0。这里调低阈值,只影响本地演示的 LOD 精度,不涉及
    // buildPointCloudOctree 的构造逻辑本身。
    pco.minNodePixelSize = 0;
    scene.add(pco);

    // 引入方式与 @pnext/three-loader README 一致:每帧调用 updatePointClouds
    // 驱动视锥剔除/可见性调度,这里只需要跑一次即可验证不抛异常、不触发网络请求。
    const { Potree } = await import("@pnext/three-loader");
    const potree = new Potree();
    potree.updatePointClouds([pco], camera, renderer);
    renderer.render(scene, camera);

    window.__spikeResult = {
      constructed: true,
      numVisiblePoints: pco.numVisiblePoints,
      error: null,
    };
  } catch (error) {
    window.__spikeResult = {
      constructed: false,
      numVisiblePoints: 0,
      error: error instanceof Error ? error.message : String(error),
    };
  }
}

void run();
