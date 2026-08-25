import { Box3, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import {
  computeAnchorFocusView,
  computeFrontView,
  computeResetView,
  computeTopView,
  computeTrajectoryFocusView,
} from "./cameraControls.js";

describe("computeResetView", () => {
  it("positions camera outside the bounding box, looking at its center", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeResetView(box);

    expect(view.target.toArray()).toEqual([5, 5, 5]);
    expect(view.position.x).toBeGreaterThan(5);
    expect(view.position.y).toBeGreaterThan(5);
    expect(view.position.z).toBeGreaterThan(5);
  });

  it("使用默认 up(0,1,0),复位视角不改变屏幕上方向", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeResetView(box);

    expect(view.up.toArray()).toEqual([0, 1, 0]);
  });
});

describe("computeFrontView", () => {
  it("相机在 -Y 方向后退,看向包围盒中心,up 显式设为世界 +Z", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeFrontView(box);

    expect(view.target.toArray()).toEqual([5, 5, 5]);
    expect(view.position.y).toBeLessThan(5);
    expect(view.position.x).toBeCloseTo(5);
    expect(view.position.z).toBeCloseTo(5);
    expect(view.up.toArray()).toEqual([0, 0, 1]);
  });
});

describe("computeTopView", () => {
  it("相机在 +Z 方向后退(从正上方向下看),up 设为世界 +Y", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeTopView(box);

    expect(view.target.toArray()).toEqual([5, 5, 5]);
    expect(view.position.z).toBeGreaterThan(5);
    expect(view.position.x).toBeCloseTo(5);
    expect(view.position.y).toBeCloseTo(5);
    expect(view.up.toArray()).toEqual([0, 1, 0]);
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

  it("复用 computeResetView 的默认 up(0,1,0)", () => {
    const view = computeTrajectoryFocusView([
      [0, 0, 0],
      [10, 0, 0],
    ]);

    expect(view?.up.toArray()).toEqual([0, 1, 0]);
  });
});

describe("computeAnchorFocusView", () => {
  it("以锚点为目标,相机退到合理距离(不贴在目标点上)", () => {
    const view = computeAnchorFocusView({ x: 5, y: 6, z: 7 });

    // target 即锚点本身
    expect(view.target.toArray()).toEqual([5, 6, 7]);
  });

  it("使用默认 up(0,1,0),与复位/轨迹聚焦视角一致", () => {
    const view = computeAnchorFocusView({ x: 0, y: 0, z: 0 });

    expect(view.up.toArray()).toEqual([0, 1, 0]);
  });

  it("相机位置不在锚点上(有后退距离,非 NaN)", () => {
    const view = computeAnchorFocusView({ x: 1, y: 2, z: 3 });

    expect(Number.isNaN(view.position.x)).toBe(false);
    expect(Number.isNaN(view.position.y)).toBe(false);
    expect(Number.isNaN(view.position.z)).toBe(false);
    // 相机不应贴在目标点:position 与 target 有距离
    const dist = view.position.distanceTo(view.target);
    expect(dist).toBeGreaterThan(0);
  });
});
