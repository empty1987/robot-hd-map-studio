import { describe, expect, it } from "vitest";
import type { BufferGeometry, Line } from "three";
import type { SemanticFeature } from "@hdmap/contracts";
import { buildChannelDraftPreview, buildChannelMarker } from "./ChannelMarker.js";

function channel(overrides: Partial<SemanticFeature> = {}): SemanticFeature {
  return {
    id: "c1",
    revisionId: "rev-1",
    featureType: "CHANNEL",
    geometry: {
      type: "LineString",
      coordinates: [
        [1, 2, 0.1],
        [3, 4, 0.2],
        [5, 6, 0.3],
      ],
    },
    properties: { direction: "FORWARD", widthMeters: 2, speedLimitKph: 5, enabled: true },
    createdAt: "x",
    updatedAt: "x",
    ...overrides,
  } as SemanticFeature;
}

function linePositions(line: Line): number[] {
  const geometry = line.geometry as BufferGeometry;
  return Array.from(geometry.getAttribute("position").array);
}

describe("buildChannelMarker", () => {
  it("builds a line through all of the feature's coordinates in order", () => {
    const group = buildChannelMarker(channel(), false);
    const line = group.children[0] as Line;
    const positions = linePositions(line);
    expect(positions).toHaveLength(9);
    expect(positions[0]).toBeCloseTo(1);
    expect(positions[1]).toBeCloseTo(2);
    expect(positions[2]).toBeCloseTo(0.1);
    expect(positions[3]).toBeCloseTo(3);
    expect(positions[4]).toBeCloseTo(4);
    expect(positions[5]).toBeCloseTo(0.2);
    expect(positions[6]).toBeCloseTo(5);
    expect(positions[7]).toBeCloseTo(6);
    expect(positions[8]).toBeCloseTo(0.3);
  });

  it("tags userData.featureId for click-to-select raycasting", () => {
    const group = buildChannelMarker(channel(), false);
    expect(group.userData.featureId).toBe("c1");
  });

  it("uses a different material color when selected", () => {
    const unselected = buildChannelMarker(channel(), false);
    const selected = buildChannelMarker(channel(), true);
    const unselectedLine = unselected.children[0] as Line;
    const selectedLine = selected.children[0] as Line;
    const unselectedMaterial = unselectedLine.material as import("three").LineBasicMaterial;
    const selectedMaterial = selectedLine.material as import("three").LineBasicMaterial;
    expect(selectedMaterial.color.getHex()).not.toBe(unselectedMaterial.color.getHex());
  });
});

describe("buildChannelDraftPreview", () => {
  it("renders a point marker (no line) when there is only 1 accumulated point", () => {
    const group = buildChannelDraftPreview([{ x: 1, y: 1, z: 0 }]);
    expect(group.children).toHaveLength(1);
    expect(group.children[0]!.type).toBe("Mesh");
  });

  it("renders a line through all accumulated points when there are 2 or more", () => {
    const points = [
      { x: 1, y: 1, z: 0 },
      { x: 2, y: 2, z: 0 },
      { x: 3, y: 3, z: 0 },
    ];
    const group = buildChannelDraftPreview(points);
    const line = group.children[0] as Line;
    expect(line.type).toBe("Line");
    const positions = linePositions(line);
    expect(positions).toHaveLength(9);
    expect(positions[0]).toBeCloseTo(1);
    expect(positions[1]).toBeCloseTo(1);
    expect(positions[2]).toBeCloseTo(0);
    expect(positions[3]).toBeCloseTo(2);
    expect(positions[4]).toBeCloseTo(2);
    expect(positions[5]).toBeCloseTo(0);
    expect(positions[6]).toBeCloseTo(3);
    expect(positions[7]).toBeCloseTo(3);
    expect(positions[8]).toBeCloseTo(0);
  });

  it("does not tag userData.featureId (draft previews are not selectable)", () => {
    const group = buildChannelDraftPreview([
      { x: 1, y: 1, z: 0 },
      { x: 2, y: 2, z: 0 },
    ]);
    expect(group.userData.featureId).toBeUndefined();
  });
});
