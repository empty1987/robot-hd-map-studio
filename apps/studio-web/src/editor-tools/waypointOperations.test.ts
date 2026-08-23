import { describe, expect, it } from "vitest";
import {
  buildCreateWaypointOperation,
  buildDeleteFeatureOperation,
  buildUpdateWaypointOperation,
} from "./waypointOperations.js";

const position = { x: 1.5, y: 2.5, z: 0.25 };
const values = { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 };

describe("waypointOperations", () => {
  it("buildCreateWaypointOperation produces a CREATE_FEATURE op matching the backend structural validator", () => {
    const op = buildCreateWaypointOperation("op-1", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-1",
      type: "CREATE_FEATURE",
      payload: {
        featureId: "feature-1",
        featureType: "WAYPOINT",
        geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
        properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
      },
    });
  });

  it("buildUpdateWaypointOperation produces an UPDATE_FEATURE op without featureType", () => {
    const op = buildUpdateWaypointOperation("op-2", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-2",
      type: "UPDATE_FEATURE",
      payload: {
        featureId: "feature-1",
        geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
        properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
      },
    });
  });

  it("buildDeleteFeatureOperation produces a DELETE_FEATURE op with just the featureId", () => {
    const op = buildDeleteFeatureOperation("op-3", "feature-1");

    expect(op).toEqual({
      operationId: "op-3",
      type: "DELETE_FEATURE",
      payload: { featureId: "feature-1" },
    });
  });
});
