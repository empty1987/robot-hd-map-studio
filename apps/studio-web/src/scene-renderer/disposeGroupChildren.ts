import type { Group } from "three";

interface Disposable {
  dispose?: () => void;
}

/**
 * `group.clear()` 只把 three.js 对象从场景图摘除,不会释放底层 GPU 资源
 * (`BufferGeometry`/`Material` 各自持有独立的 GPU buffer/贴图,需要显式调用
 * `dispose()`)。每次 marker 重建前先递归 dispose 旧 children 的 geometry/
 * material,再 `clear()`,避免反复选中/切换对象时持续泄漏显存——marker 越复杂
 * (如 ZONE 的填充面 Mesh)泄漏越明显。用 `traverse()` 而不是只看直接
 * children,因为部分 marker(如 ZoneMarker)本身是嵌套 Group。
 */
export function disposeGroupChildren(group: Group): void {
  group.traverse((object) => {
    const geometry = (object as { geometry?: Disposable }).geometry;
    geometry?.dispose?.();
    const material = (object as { material?: Disposable | Disposable[] }).material;
    if (Array.isArray(material)) {
      material.forEach((m) => m.dispose?.());
    } else {
      material?.dispose?.();
    }
  });
}
