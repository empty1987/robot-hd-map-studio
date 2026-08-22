import { describe, expect, it } from "vitest";
import { buildCreateDockOperation, buildUpdateDockOperation } from "./dockOperations.js";

const position = { x: 3, y: 4, z: 0.1 };
const values = {
  dockType: "CHARGING",
  headingDeg: 180,
  clearanceMeters: 1.5,
  isLocalizationAnchor: true,
};

describe("dockOperations", () => {
  it("buildCreateDockOperation produces a CREATE_FEATURE op matching the backend structural validator", () => {
    const op = buildCreateDockOperation("op-1", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-1",
      type: "CREATE_FEATURE",
      payload: {
        featureId: "feature-1",
        featureType: "DOCK",
        geometry: { type: "Point", coordinates: [3, 4, 0.1] },
        properties: {
          dockType: "CHARGING",
          headingDeg: 180,
          clearanceMeters: 1.5,
          isLocalizationAnchor: true,
        },
      },
    });
  });

  it("buildUpdateDockOperation produces an UPDATE_FEATURE op without featureType", () => {
    const op = buildUpdateDockOperation("op-2", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-2",
      type: "UPDATE_FEATURE",
      payload: {
        featureId: "feature-1",
        geometry: { type: "Point", coordinates: [3, 4, 0.1] },
        properties: {
          dockType: "CHARGING",
          headingDeg: 180,
          clearanceMeters: 1.5,
          isLocalizationAnchor: true,
        },
      },
    });
  });

  it("preserves isLocalizationAnchor: false explicitly (not omitted)", () => {
    const op = buildCreateDockOperation("op-3", "feature-1", position, {
      ...values,
      isLocalizationAnchor: false,
    });
    expect(
      (op.payload as { properties: { isLocalizationAnchor: boolean } }).properties
        .isLocalizationAnchor,
    ).toBe(false);
  });
});
