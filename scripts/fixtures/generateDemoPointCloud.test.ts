import { describe, expect, it } from "vitest";
import { generateDemoPointCloud } from "./generateDemoPointCloud.js";

describe("generateDemoPointCloud", () => {
  it("produces a deterministic ASCII PCD ground strip plus two wall clusters", () => {
    const result = generateDemoPointCloud();

    // 地面网格:x 0..40 步进0.5(81 列)× y -1.5..1.5 步进0.5(7 行)= 567
    // 左侧墙体:x [10,12] 步进0.5(5 列)× z [0,2] 步进0.5(5 层)= 25
    // 门岗点簇:x [28,30] 步进0.5(5 列)× z [0,2] 步进0.5(5 层)= 25
    const expectedPointCount = 81 * 7 + 25 + 25;

    const lines = result.pcdText.trim().split("\n");
    const pointsHeaderLine = lines.find((line) => line.startsWith("POINTS"));
    expect(pointsHeaderLine).toBe(`POINTS ${expectedPointCount}`);

    const dataIndex = lines.findIndex((line) => line.startsWith("DATA"));
    const pointLines = lines.slice(dataIndex + 1);
    expect(pointLines).toHaveLength(expectedPointCount);
  });

  it("is fully deterministic across repeated calls (no randomness)", () => {
    const first = generateDemoPointCloud();
    const second = generateDemoPointCloud();
    expect(first.pcdText).toBe(second.pcdText);
    expect(first.trajectory).toEqual(second.trajectory);
  });

  it("produces a trajectory that runs along the ground strip centerline", () => {
    const result = generateDemoPointCloud();
    expect(result.trajectory.length).toBe(21); // 0..40 步进2
    expect(result.trajectory[0]).toMatchObject({ sequence: 0, position: [0, 0, 0.5] });
    expect(result.trajectory.at(-1)).toMatchObject({ sequence: 20, position: [40, 0, 0.5] });
  });
});
