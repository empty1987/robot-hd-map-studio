import { describe, expect, it } from "vitest";
import type { TrajectoryKeyframe } from "@hdmap/contracts";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";

function keyframe(sequence: number, position: [number, number, number]): TrajectoryKeyframe {
  return { sequence, position, headingDeg: 0, timestamp: "2026-08-10T00:00:00Z" };
}

describe("buildTrajectoryLine", () => {
  it("orders vertices by sequence and encodes them into the line geometry", () => {
    const line = buildTrajectoryLine([keyframe(1, [10, 10, 10]), keyframe(0, [0, 0, 0])]);

    const positionAttr = line.geometry.getAttribute("position");
    expect(Array.from(positionAttr.array)).toEqual([0, 0, 0, 10, 10, 10]);
  });
});

describe("trajectoryPositions", () => {
  it("extracts position tuples in input order", () => {
    const result = trajectoryPositions([keyframe(0, [1, 2, 3]), keyframe(1, [4, 5, 6])]);
    expect(result).toEqual([
      [1, 2, 3],
      [4, 5, 6],
    ]);
  });
});
