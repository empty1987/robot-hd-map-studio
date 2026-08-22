import { describe, expect, it } from "vitest";
import {
  ZONE_TYPES,
  type GroundPosition,
  finalizeZoneDraftPoints,
  buildCreateZoneOperation,
  buildUpdateZoneOperation,
} from "./zoneOperations.js";

describe("zoneOperations", () => {
  it("导出四个 zoneType 枚举值", () => {
    const values = ZONE_TYPES.map((t) => t.value);
    expect(values).toEqual(["NO_GO_ZONE", "SPEED_ZONE", "SLOW_ZONE", "GEOFENCE"]);
  });

  it("finalizeZoneDraftPoints 去双击重复点后自动闭合(首尾重合),点数≥4 返回", () => {
    // 用户点了 3 个不同顶点,双击产生第 4 个重复点
    const p1: GroundPosition = { x: 0, y: 0, z: 0 };
    const p2: GroundPosition = { x: 3, y: 0, z: 0 };
    const p3: GroundPosition = { x: 3, y: 3, z: 0 };
    const p4: GroundPosition = { x: 3, y: 3, z: 0 }; // 双击重复点
    const result = finalizeZoneDraftPoints([p1, p2, p3, p4]);
    // 去掉末尾双击重复点 → [p1,p2,p3],首尾不重合 → 追加 p1 闭合 → [p1,p2,p3,p1] 共 4 点
    expect(result).toEqual([p1, p2, p3, p1]);
  });

  it("finalizeZoneDraftPoints 点数不足(<3 不同顶点)返回 null", () => {
    const p1: GroundPosition = { x: 0, y: 0, z: 0 };
    const p2: GroundPosition = { x: 3, y: 0, z: 0 };
    const p3: GroundPosition = { x: 3, y: 0, z: 0 }; // 双击重复点
    // 去双击重复点 → [p1,p2],首尾不重合 → 追加 p1 → [p1,p2,p1] 共 3 点 < 4 → null
    expect(finalizeZoneDraftPoints([p1, p2, p3])).toBeNull();
  });

  it("buildCreateZoneOperation 构造 Polygon 外环 + properties", () => {
    const p1: GroundPosition = { x: 0, y: 0, z: 0 };
    const p2: GroundPosition = { x: 3, y: 0, z: 0 };
    const p3: GroundPosition = { x: 3, y: 3, z: 0 };
    const closed = [p1, p2, p3, p1];
    const op = buildCreateZoneOperation("op-1", "z-1", closed, {
      zoneType: "NO_GO_ZONE",
      enabled: true,
      speedLimitKph: null,
    });
    expect(op.type).toBe("CREATE_FEATURE");
    expect(op.payload).toEqual({
      featureId: "z-1",
      featureType: "ZONE",
      geometry: { type: "Polygon", coordinates: [[[0, 0, 0], [3, 0, 0], [3, 3, 0], [0, 0, 0]]] },
      properties: { zoneType: "NO_GO_ZONE", enabled: true, speedLimitKph: null },
    });
  });

  it("buildUpdateZoneOperation 不带 featureType,带 speedLimitKph 数字", () => {
    const p1: GroundPosition = { x: 0, y: 0, z: 0 };
    const op = buildUpdateZoneOperation("op-2", "z-1", [p1, p1, p1, p1], {
      zoneType: "SPEED_ZONE",
      enabled: false,
      speedLimitKph: 15,
    });
    expect(op.type).toBe("UPDATE_FEATURE");
    expect(op.payload).not.toHaveProperty("featureType");
    expect(op.payload.properties).toEqual({ zoneType: "SPEED_ZONE", enabled: false, speedLimitKph: 15 });
  });
});
