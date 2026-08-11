import { Box3, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import { buildOctreeGeometry } from "./buildPointCloudOctree.js";

describe("buildOctreeGeometry", () => {
  it("builds a root node with one child leaf per input, geometry pre-populated and marked loaded", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const leafBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(5, 5, 5));
    const positions = new Float32Array([0, 0, 0, 1, 1, 1, 2, 2, 2]);

    const pcoGeometry = buildOctreeGeometry(rootBoundingBox, [
      { id: "chunk-0-0", boundingBox: leafBoundingBox, positions },
    ]);

    expect(pcoGeometry.root.loaded).toBe(true);
    // PointCloudOctreeGeometryNode.children 是库内部固定的 8 槽数组(每个八叉树
    // 节点最多 8 个子节点,未使用的槽位为 null),数组长度恒为 8,因此这里断言
    // "非空槽位数等于叶子数",而不是断言数组本身的 length。
    expect(pcoGeometry.root.children.filter((node) => node !== null)).toHaveLength(1);

    const child = pcoGeometry.nodes["chunk-0-0"];
    expect(child).toBeDefined();
    expect(child?.loaded).toBe(true);
    expect(child?.numPoints).toBe(3);
    expect(child?.geometry?.getAttribute("position").count).toBe(3);
  });

  it("throws when given an empty leaves array", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(1, 1, 1));
    expect(() => buildOctreeGeometry(rootBoundingBox, [])).toThrow(/不能为空/);
  });

  it("never invokes the underlying loader's network/load hooks during construction", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(1, 1, 1));
    const positions = new Float32Array([0, 0, 0]);

    // 构造过程中不应有任何异常抛出——loaderStub 的 xhrRequest/load 一旦被调用就会
    // 主动 throw,所以"整个构造流程不抛异常"就是"从未触发网络加载"的证明。
    expect(() =>
      buildOctreeGeometry(rootBoundingBox, [
        { id: "leaf", boundingBox: rootBoundingBox.clone(), positions },
      ]),
    ).not.toThrow();
  });
});
