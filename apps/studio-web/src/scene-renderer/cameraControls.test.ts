import { Box3, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";

describe("computeResetView", () => {
  it("positions camera outside the bounding box, looking at its center", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeResetView(box);

    expect(view.target.toArray()).toEqual([5, 5, 5]);
    expect(view.position.x).toBeGreaterThan(5);
    expect(view.position.y).toBeGreaterThan(5);
    expect(view.position.z).toBeGreaterThan(5);
  });
});

describe("computeTrajectoryFocusView", () => {
  it("returns null for an empty trajectory", () => {
    expect(computeTrajectoryFocusView([])).toBeNull();
  });

  it("computes a view centered on the trajectory's bounding box", () => {
    const view = computeTrajectoryFocusView([
      [0, 0, 0],
      [10, 0, 0],
      [10, 10, 0],
    ]);

    expect(view?.target.toArray()).toEqual([5, 5, 0]);
  });
});
