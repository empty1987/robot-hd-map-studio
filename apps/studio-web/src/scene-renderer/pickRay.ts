import { type Camera, type Ray, Raycaster, Vector2 } from "three";

/**
 * 把鼠标点击的屏幕坐标(clientX/clientY)转换成 NDC,再用 Three.js 内置 Raycaster
 * 求出世界空间射线——不自己实现射线数学,复用 Raycaster.setFromCamera。
 */
export function rayFromClientPoint(
  camera: Camera,
  canvas: HTMLCanvasElement,
  clientX: number,
  clientY: number,
): Ray {
  const rect = canvas.getBoundingClientRect();
  const ndc = new Vector2(
    ((clientX - rect.left) / rect.width) * 2 - 1,
    -((clientY - rect.top) / rect.height) * 2 + 1,
  );
  const raycaster = new Raycaster();
  raycaster.setFromCamera(ndc, camera);
  return raycaster.ray;
}
