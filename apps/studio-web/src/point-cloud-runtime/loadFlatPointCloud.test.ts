import { afterEach, describe, expect, it, vi } from "vitest";
import { BufferAttribute, Points } from "three";
import { intensityToGrayscale, loadFlatPointCloud } from "./loadFlatPointCloud.js";

describe("intensityToGrayscale", () => {
  it("线性归一化到 [0,1],最小值变 0、最大值变 1(样本量小,百分位裁剪不生效)", () => {
    const result = intensityToGrayscale(new Float32Array([10, 20, 30]));

    expect(Array.from(result)).toEqual([0, 0, 0, 0.5, 0.5, 0.5, 1, 1, 1]);
  });

  it("所有值相同时不除零,统一映射成 0", () => {
    const result = intensityToGrayscale(new Float32Array([5, 5]));

    expect(Array.from(result)).toEqual([0, 0, 0, 0, 0, 0]);
  });

  it("离群高值不会把主体数据压暗(2026-08-21 真实数据复现的偏暗 bug)", () => {
    // 100 个点均匀分布在 [0,100],再混入 1 个离群值 1000——如果直接用全局
    // min/max(旧实现),中位数附近的点会被压到 ~0.05 的灰度;百分位裁剪后,
    // 主体数据应该能铺满到接近 1。
    const body = Array.from({ length: 100 }, (_, i) => i);
    const withOutlier = new Float32Array([...body, 1000]);

    const result = intensityToGrayscale(withOutlier);

    const medianGray = result[50 * 3]!; // 对应原始值 50 的那个点
    expect(medianGray).toBeGreaterThan(0.4);
    // 离群值本身被裁到 1(clamp 上限),不会因为归一化公式产生负值/爆表。
    const outlierGray = result[100 * 3]!;
    expect(outlierGray).toBe(1);
  });
});

describe("loadFlatPointCloud", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("下载并解析 PCD,建出带 position/color 属性的 THREE.Points", async () => {
    const header =
      "VERSION 0.7\nFIELDS x y z intensity\nSIZE 4 4 4 4\nTYPE F F F F\n" +
      "COUNT 1 1 1 1\nWIDTH 1\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 1\nDATA ascii\n" +
      "1 2 3 42\n";
    const buffer = new TextEncoder().encode(header).buffer as ArrayBuffer;

    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        arrayBuffer: () => Promise.resolve(buffer),
      }),
    );

    const result = await loadFlatPointCloud("http://example.com/raw.pcd");

    expect(result.pointCount).toBe(1);
    expect(result.points).toBeInstanceOf(Points);
    const position = result.points.geometry.getAttribute("position") as BufferAttribute;
    expect(Array.from(position.array)).toEqual([1, 2, 3]);
    expect(result.points.geometry.getAttribute("color")).toBeDefined();
  });

  it("HTTP 非 2xx 时抛出明确错误,不静默返回空点云", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({ ok: false, status: 403, arrayBuffer: () => Promise.resolve() }),
    );

    await expect(loadFlatPointCloud("http://example.com/raw.pcd")).rejects.toThrow(/403/);
  });
});
