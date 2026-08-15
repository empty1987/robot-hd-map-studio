import { describe, expect, it } from "vitest";
import type { SemanticFeature } from "@hdmap/contracts";
import { buildWaypointMarker } from "./WaypointMarker.js";

function waypoint(overrides: Partial<SemanticFeature> = {}): SemanticFeature {
  return {
    id: "f1",
    revisionId: "rev-1",
    featureType: "WAYPOINT",
    geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
    properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
    createdAt: "x",
    updatedAt: "x",
    ...overrides,
  } as SemanticFeature;
}

describe("buildWaypointMarker", () => {
  it("positions the marker group at the feature's coordinates", () => {
    const group = buildWaypointMarker(waypoint(), false);
    expect(group.position.x).toBeCloseTo(1.5);
    expect(group.position.y).toBeCloseTo(2.5);
    expect(group.position.z).toBeCloseTo(0.25);
  });

  it("tags userData.featureId for click-to-select raycasting", () => {
    const group = buildWaypointMarker(waypoint(), false);
    expect(group.userData.featureId).toBe("f1");
  });

  it("uses a different material color when selected", () => {
    const unselected = buildWaypointMarker(waypoint(), false);
    const selected = buildWaypointMarker(waypoint(), true);
    const unselectedMesh = unselected.children[0] as import("three").Mesh;
    const selectedMesh = selected.children[0] as import("three").Mesh;
    const unselectedMaterial = unselectedMesh.material as import("three").MeshBasicMaterial;
    const selectedMaterial = selectedMesh.material as import("three").MeshBasicMaterial;
    expect(selectedMaterial.color.getHex()).not.toBe(unselectedMaterial.color.getHex());
  });
});
