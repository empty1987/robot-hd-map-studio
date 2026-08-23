import { describe, expect, it } from "vitest";
import {
  buildCreateFacilityOperation,
  buildUpdateFacilityOperation,
  finalizeFacilityDraftPoints,
  FACILITY_TYPES,
  RISK_LEVELS,
} from "./facilityOperations.js";

describe("finalizeFacilityDraftPoints", () => {
  it("剥离末尾全部重复点后 >=2 返回(真实事件流:click(p1) click(p2) dblclick(p2),dblclick 本身触发 2 次 click)", () => {
    const pts = [
      { x: 1, y: 2, z: 3 },
      { x: 4, y: 5, z: 6 },
      { x: 4, y: 5, z: 6 },
      { x: 4, y: 5, z: 6 },
    ];
    expect(finalizeFacilityDraftPoints(pts)).toEqual([{ x: 1, y: 2, z: 3 }, { x: 4, y: 5, z: 6 }]);
  });
  it("去重后 <2 返回 null(真实事件流:单独 dblclick 触发 2 次 click)", () => {
    expect(finalizeFacilityDraftPoints([{ x: 1, y: 2, z: 3 }, { x: 1, y: 2, z: 3 }])).toBeNull();
  });
});

describe("buildCreateFacilityOperation", () => {
  it("payload 形状正确,坐标顺序保留", () => {
    const op = buildCreateFacilityOperation(
      "op1", "f1",
      [{ x: 1, y: 2, z: 3 }, { x: 4, y: 5, z: 6 }],
      { facilityType: "STOP_LINE", riskLevel: "LOW" },
    );
    expect(op).toEqual({
      operationId: "op1",
      type: "CREATE_FEATURE",
      payload: {
        featureId: "f1",
        featureType: "FACILITY",
        geometry: { type: "LineString", coordinates: [[1, 2, 3], [4, 5, 6]] },
        properties: { facilityType: "STOP_LINE", riskLevel: "LOW" },
      },
    });
  });
});

describe("buildUpdateFacilityOperation", () => {
  it("UPDATE 不带 featureType,带 featureId", () => {
    const op = buildUpdateFacilityOperation(
      "op2", "f1",
      [{ x: 1, y: 2, z: 3 }],
      { facilityType: "GATE_LINE", riskLevel: "HIGH" },
    );
    expect(op.type).toBe("UPDATE_FEATURE");
    expect(op.payload.featureType).toBeUndefined();
    expect(op.payload.properties).toEqual({ facilityType: "GATE_LINE", riskLevel: "HIGH" });
  });
});

describe("枚举常量", () => {
  it("FACILITY_TYPES 含三类", () => {
    expect(FACILITY_TYPES.map((t) => t.value)).toEqual(["STOP_LINE", "SPEED_BUMP", "GATE_LINE"]);
  });
  it("RISK_LEVELS 含三档", () => {
    expect(RISK_LEVELS.map((r) => r.value)).toEqual(["LOW", "MEDIUM", "HIGH"]);
  });
});
