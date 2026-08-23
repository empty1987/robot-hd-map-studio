import { PerspectiveCamera, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import { rayFromClientPoint } from "./pickRay.js";

function fakeCanvas(rect: Partial<DOMRect>): HTMLCanvasElement {
  const canvas = document.createElement("canvas");
  canvas.getBoundingClientRect = () =>
    ({ left: 0, top: 0, width: 800, height: 600, ...rect }) as DOMRect;
  return canvas;
}

describe("rayFromClientPoint", () => {
  it("a click at the canvas center points roughly along the camera's forward direction", () => {
    const camera = new PerspectiveCamera(60, 800 / 600, 0.1, 1000);
    camera.position.set(0, 0, 10);
    camera.lookAt(0, 0, 0);
    camera.updateMatrixWorld();
    const canvas = fakeCanvas({});

    const ray = rayFromClientPoint(camera, canvas, 400, 300);

    const forward = new Vector3(0, 0, -1).applyQuaternion(camera.quaternion).normalize();
    expect(ray.direction.dot(forward)).toBeGreaterThan(0.99);
  });

  it("a click at the top-left corner produces a different direction than the center", () => {
    const camera = new PerspectiveCamera(60, 800 / 600, 0.1, 1000);
    camera.position.set(0, 0, 10);
    camera.lookAt(0, 0, 0);
    camera.updateMatrixWorld();
    const canvas = fakeCanvas({});

    const center = rayFromClientPoint(camera, canvas, 400, 300);
    const corner = rayFromClientPoint(camera, canvas, 0, 0);

    expect(corner.direction.equals(center.direction)).toBe(false);
  });
});
