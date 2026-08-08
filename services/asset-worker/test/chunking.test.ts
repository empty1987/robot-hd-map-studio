import { describe, expect, it } from "vitest";
import { chunkPoints } from "../src/chunking.js";

describe("chunkPoints", () => {
  it("groups points into grid cells by XY position and reports bounding box + count", () => {
    // 6 个点,cellSize=10 时应分成 2 个格子:(0,0) 附近三个点、(15,15) 附近三个点。
    const points = new Float32Array([
      0, 0, 1, 1, 1, 1.2, 2, 2, 0.8, // cell (0,0)
      15, 15, 2, 16, 16, 2.1, 17, 14, 1.9, // cell (1,1)
    ]);

    const chunks = chunkPoints(points, 10);

    expect(chunks).toHaveLength(2);
    const totalPoints = chunks.reduce((sum, c) => sum + c.pointCount, 0);
    expect(totalPoints).toBe(6);

    const firstCell = chunks.find((c) => c.pointCount === 3 && c.boundingBox[0] === 0);
    expect(firstCell).toBeDefined();
    // Float32Array 精度：使用 toBeCloseTo 而非 toEqual
    expect(firstCell?.boundingBox[0]).toBeCloseTo(0, 5);
    expect(firstCell?.boundingBox[1]).toBeCloseTo(0, 5);
    expect(firstCell?.boundingBox[2]).toBeCloseTo(0.8, 5);
    expect(firstCell?.boundingBox[3]).toBeCloseTo(2, 5);
    expect(firstCell?.boundingBox[4]).toBeCloseTo(2, 5);
    expect(firstCell?.boundingBox[5]).toBeCloseTo(1.2, 5);
  });

  it("assigns stable chunkId based on grid coordinates so re-chunking is deterministic", () => {
    const points = new Float32Array([0, 0, 0, 1, 1, 1]);
    const first = chunkPoints(points, 10);
    const second = chunkPoints(points, 10);
    expect(first[0]?.chunkId).toBe(second[0]?.chunkId);
  });

  it("returns empty array for empty input", () => {
    expect(chunkPoints(new Float32Array([]), 10)).toEqual([]);
  });
});
