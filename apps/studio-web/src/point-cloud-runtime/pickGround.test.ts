import { Ray, Vector3 } from "three";
import { describe, expect, it, vi } from "vitest";
import type { PointCloudOctree } from "@pnext/three-loader";
import { pickGround } from "./pickGround.js";

function fakePointCloud(pickResult: unknown): PointCloudOctree {
  return { pick: vi.fn().mockReturnValue(pickResult) } as unknown as PointCloudOctree;
}

describe("pickGround", () => {
  it("returns confident:true with position/normal when the pick hits a point", () => {
    const pointCloud = fakePointCloud({
      position: new Vector3(1, 2, 3),
      normal: new Vector3(0, 0, 1),
    });

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({
      confident: true,
      position: { x: 1, y: 2, z: 3 },
      normal: { x: 0, y: 0, z: 1 },
    });
  });

  it("returns confident:true with normal:null when the hit has no normal", () => {
    const pointCloud = fakePointCloud({ position: new Vector3(1, 2, 3) });

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: true, position: { x: 1, y: 2, z: 3 }, normal: null });
  });

  it("returns confident:false when pick() misses (returns null)", () => {
    const pointCloud = fakePointCloud(null);

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: false });
  });

  it("returns confident:false when pick() returns a hit without a position", () => {
    const pointCloud = fakePointCloud({});

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: false });
  });
});
