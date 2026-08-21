import { describe, expect, it } from "vitest";
import {
  BufferAttribute,
  BufferGeometry,
  PerspectiveCamera,
  Points,
  PointsMaterial,
  Ray,
  Vector3,
} from "three";
import { pickGroundFlat } from "./pickGroundFlat.js";

function buildPointCloud(positions: number[]): Points {
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new BufferAttribute(new Float32Array(positions), 3));
  return new Points(geometry, new PointsMaterial());
}

describe("pickGroundFlat", () => {
  it("命中射线附近的点时返回该点坐标,normal 恒为 null", () => {
    const pointCloud = buildPointCloud([0, 0, -5, 10, 10, -5]);
    const camera = new PerspectiveCamera(60, 1, 0.1, 1000);
    camera.position.set(0, 0, 0);
    camera.updateMatrixWorld();
    const ray = new Ray(new Vector3(0, 0, 0), new Vector3(0, 0, -1));

    const result = pickGroundFlat(pointCloud, camera, ray);

    expect(result.confident).toBe(true);
    if (result.confident) {
      expect(result.position.x).toBeCloseTo(0);
      expect(result.position.z).toBeCloseTo(-5);
      expect(result.normal).toBeNull();
    }
  });

  it("射线附近没有点时返回不可信", () => {
    const pointCloud = buildPointCloud([100, 100, 100]);
    const camera = new PerspectiveCamera(60, 1, 0.1, 1000);
    camera.position.set(0, 0, 0);
    camera.updateMatrixWorld();
    const ray = new Ray(new Vector3(0, 0, 0), new Vector3(0, 0, -1));

    const result = pickGroundFlat(pointCloud, camera, ray);

    expect(result.confident).toBe(false);
  });
});
