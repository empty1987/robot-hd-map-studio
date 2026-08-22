import { describe, expect, it } from "vitest";
import { buildFacilityMarker, buildFacilityDraftPreview } from "./FacilityMarker.js";
import type { SemanticFeature } from "@hdmap/contracts";

/** 构造一个最小可用的 FACILITY SemanticFeature,几何体用 as 断言绕过联合类型。 */
function makeFacility(coordinates: [number, number, number][]): SemanticFeature {
  return {
    id: "f1",
    revisionId: "rev-1",
    featureType: "FACILITY",
    geometry: { type: "LineString", coordinates } as unknown as SemanticFeature["geometry"],
    properties: {} as unknown as SemanticFeature["properties"],
    createdAt: "x",
    updatedAt: "x",
  };
}

describe("buildFacilityMarker", () => {
  it("按坐标序列建折线,userData.featureId 供拾取回查", () => {
    const group = buildFacilityMarker(makeFacility([[0, 0, 0], [2, 0, 0]]), false);
    expect(group.userData.featureId).toBe("f1");
    const line = group.children[0];
    expect(line).toBeDefined();
  });

  it("选中态用不同颜色", () => {
    const unselected = buildFacilityMarker(makeFacility([[0, 0, 0], [2, 0, 0]]), false);
    const selected = buildFacilityMarker(makeFacility([[0, 0, 0], [2, 0, 0]]), true);
    // 两个 Line 的材质颜色不同(具体色值不硬断言,只断言不相等)
    const c1 = (unselected.children[0] as unknown as { material: { color: { getHex: () => number } } }).material.color.getHex();
    const c2 = (selected.children[0] as unknown as { material: { color: { getHex: () => number } } }).material.color.getHex();
    expect(c1).not.toBe(c2);
  });
});

describe("buildFacilityDraftPreview", () => {
  it("0 点返回空 group", () => {
    expect(buildFacilityDraftPreview([]).children.length).toBe(0);
  });

  it("1 点画小球占位", () => {
    const group = buildFacilityDraftPreview([{ x: 1, y: 2, z: 3 }]);
    expect(group.children.length).toBe(1);
  });

  it(">=2 点画折线", () => {
    const group = buildFacilityDraftPreview([
      { x: 1, y: 2, z: 3 },
      { x: 4, y: 5, z: 6 },
    ]);
    expect(group.children.length).toBe(1);
  });

  it("预览不挂 userData.featureId(不可拾取选中)", () => {
    const group = buildFacilityDraftPreview([
      { x: 1, y: 2, z: 3 },
      { x: 4, y: 5, z: 6 },
    ]);
    expect(group.userData.featureId).toBeUndefined();
  });
});
