import { describe, expect, it } from "vitest";
import type { ChunkDescriptor } from "@hdmap/contracts";
import { planOctree } from "./octreeAdapter.js";

function chunk(
  id: string,
  box: [number, number, number, number, number, number],
): ChunkDescriptor {
  return { chunkId: id, lod: 0, boundingBox: box, pointCount: 10, uri: `http://x/${id}.bin` };
}

describe("planOctree", () => {
  it("computes root bounding box as the union of all chunk bounding boxes", () => {
    const plan = planOctree({
      chunks: [chunk("a", [0, 0, 0, 5, 5, 5]), chunk("b", [5, 5, 5, 10, 10, 10])],
    });

    expect(plan.rootBoundingBox.min.toArray()).toEqual([0, 0, 0]);
    expect(plan.rootBoundingBox.max.toArray()).toEqual([10, 10, 10]);
    expect(plan.leaves).toHaveLength(2);
    expect(plan.leaves.map((leaf) => leaf.id)).toEqual(["a", "b"]);
  });

  it("throws when manifest has no chunks", () => {
    expect(() => planOctree({ chunks: [] })).toThrow(/不含任何 chunk/);
  });
});
