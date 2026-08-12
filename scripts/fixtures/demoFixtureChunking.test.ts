import { describe, expect, it } from "vitest";
import { chunkPoints } from "@hdmap/asset-worker/src/chunking.js";
import { parseAsciiPcd } from "@hdmap/asset-worker/src/pcdParser.js";
import { generateDemoPointCloud } from "./generateDemoPointCloud.js";

/**
 * demo:m0 实际调用 asset-worker 时使用的格网尺寸,必须与 seedDemoFixture.ts
 * 传给 /internal/process-asset 的 cellSizeMeters 保持一致。
 */
const DEMO_CELL_SIZE_METERS = 20;

/**
 * 前端 buildOctreeGeometry 单层八叉树的硬性上限(见
 * apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts)。
 * 多层分组尚未实现,超过这个数字浏览器会直接渲染失败。
 */
const OCTREE_SINGLE_LEVEL_MAX_CHILDREN = 8;

describe("demo fixture chunking stays within the frontend octree limit", () => {
  it("produces at most 8 chunks with the cellSizeMeters used by demo:m0", () => {
    const { pcdText } = generateDemoPointCloud();
    const points = parseAsciiPcd(Buffer.from(pcdText, "utf-8"));
    const chunks = chunkPoints(points, DEMO_CELL_SIZE_METERS);

    expect(chunks.length).toBeLessThanOrEqual(OCTREE_SINGLE_LEVEL_MAX_CHILDREN);
  });
});
