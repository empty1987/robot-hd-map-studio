import { describe, expect, it } from "vitest";
import type { Mesh, MeshBasicMaterial } from "three";
import type { SemanticFeature } from "@hdmap/contracts";
import { buildDockMarker } from "./DockMarker.js";

function dock(overrides: Partial<SemanticFeature> = {}): SemanticFeature {
  return {
    id: "d1",
    revisionId: "rev-1",
    featureType: "DOCK",
    geometry: { type: "Point", coordinates: [3, 4, 0.1] },
    properties: {
      dockType: "CHARGING",
      headingDeg: 180,
      clearanceMeters: 1.5,
      isLocalizationAnchor: true,
    },
    createdAt: "x",
    updatedAt: "x",
    ...overrides,
  } as SemanticFeature;
}

describe("buildDockMarker", () => {
  it("positions the marker group at the feature's coordinates", () => {
    const group = buildDockMarker(dock(), false);
    expect(group.position.x).toBeCloseTo(3);
    expect(group.position.y).toBeCloseTo(4);
    expect(group.position.z).toBeCloseTo(0.1);
  });

  it("tags userData.featureId for click-to-select raycasting", () => {
    const group = buildDockMarker(dock(), false);
    expect(group.userData.featureId).toBe("d1");
  });

  it("uses a different material color when selected", () => {
    const unselected = buildDockMarker(dock(), false);
    const selected = buildDockMarker(dock(), true);
    const unselectedMesh = unselected.children[0] as Mesh;
    const selectedMesh = selected.children[0] as Mesh;
    const unselectedMaterial = unselectedMesh.material as MeshBasicMaterial;
    const selectedMaterial = selectedMesh.material as MeshBasicMaterial;
    expect(selectedMaterial.color.getHex()).not.toBe(unselectedMaterial.color.getHex());
  });

  it("orients the cylinder upright along the world Z axis (not lying on its side)", () => {
    const group = buildDockMarker(dock(), false);
    const mesh = group.children[0] as Mesh;
    expect(mesh.rotation.x).toBeCloseTo(Math.PI / 2);
  });
});
