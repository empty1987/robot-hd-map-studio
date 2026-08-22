import { describe, expect, it } from "vitest";
import { buildZoneMarker, buildZoneDraftPreview } from "./ZoneMarker.js";
import type { SemanticFeature } from "@hdmap/contracts";

/**
 * 构造一个最小可用的 ZONE SemanticFeature。
 * Polygon 外环是"数组的数组",coordinates[0] 为外环,这里用 4 点闭合矩形。
 */
function makeZone(
  coordinates: [number, number, number][][],
): SemanticFeature {
  return {
    id: "z1",
    revisionId: "rev-1",
    featureType: "ZONE",
    geometry: { type: "Polygon", coordinates } as unknown as SemanticFeature["geometry"],
    properties: {} as unknown as SemanticFeature["properties"],
    createdAt: "x",
    updatedAt: "x",
  };
}

describe("buildZoneMarker", () => {
  it("按外环构造填充面+边线,userData.featureId 供拾取回查", () => {
    const group = buildZoneMarker(
      makeZone([[[0, 0, 0], [3, 0, 0], [3, 3, 0], [0, 0, 0]]]),
      false,
    );
    expect(group.userData.featureId).toBe("z1");
    // 方案 A:填充面(Mesh)+ 边线(LineLoop),共 2 个子对象
    expect(group.children.length).toBe(2);
  });

  it("选中态用不同颜色", () => {
    const ring: [number, number, number][][] = [
      [[0, 0, 0], [3, 0, 0], [3, 3, 0], [0, 0, 0]],
    ];
    const unselected = buildZoneMarker(makeZone(ring), false);
    const selected = buildZoneMarker(makeZone(ring), true);
    // 取填充面(Mesh,children[0])的材质颜色,断言不相等(不硬断言具体色值)
    const c1 = (
      unselected.children[0] as unknown as {
        material: { color: { getHex: () => number } };
      }
    ).material.color.getHex();
    const c2 = (
      selected.children[0] as unknown as {
        material: { color: { getHex: () => number } };
      }
    ).material.color.getHex();
    expect(c1).not.toBe(c2);
  });
});

describe("buildZoneDraftPreview", () => {
  it("0 点返回空 group", () => {
    expect(buildZoneDraftPreview([]).children.length).toBe(0);
  });

  it("1 点画小球占位", () => {
    const group = buildZoneDraftPreview([{ x: 1, y: 2, z: 3 }]);
    expect(group.children.length).toBe(1);
  });

  it(">=2 点画闭合预览", () => {
    const group = buildZoneDraftPreview([
      { x: 0, y: 0, z: 0 },
      { x: 3, y: 0, z: 0 },
      { x: 3, y: 3, z: 0 },
    ]);
    expect(group.children.length).toBeGreaterThanOrEqual(1);
  });

  it("预览不挂 userData.featureId(不可拾取选中)", () => {
    const group = buildZoneDraftPreview([
      { x: 0, y: 0, z: 0 },
      { x: 3, y: 0, z: 0 },
    ]);
    expect(group.userData.featureId).toBeUndefined();
  });
});
