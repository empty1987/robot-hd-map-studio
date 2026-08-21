import { describe, expect, it } from "vitest";
import { buildCreateChannelOperation, buildUpdateChannelOperation } from "./channelOperations.js";

const points = [
  { x: 1, y: 2, z: 0.1 },
  { x: 3, y: 4, z: 0.2 },
];
const values = { direction: "FORWARD", widthMeters: 2.4, speedLimitKph: 8, enabled: true };

describe("channelOperations", () => {
  it("buildCreateChannelOperation produces a CREATE_FEATURE op matching the backend structural validator", () => {
    const op = buildCreateChannelOperation("op-1", "feature-1", points, values);

    expect(op).toEqual({
      operationId: "op-1",
      type: "CREATE_FEATURE",
      payload: {
        featureId: "feature-1",
        featureType: "CHANNEL",
        geometry: {
          type: "LineString",
          coordinates: [
            [1, 2, 0.1],
            [3, 4, 0.2],
          ],
        },
        properties: { direction: "FORWARD", widthMeters: 2.4, speedLimitKph: 8, enabled: true },
      },
    });
  });

  it("buildCreateChannelOperation preserves point order (direction semantics depend on it)", () => {
    const reversed = [...points].reverse();
    const op = buildCreateChannelOperation("op-1", "feature-1", reversed, values);
    expect((op.payload as { geometry: { coordinates: number[][] } }).geometry.coordinates).toEqual([
      [3, 4, 0.2],
      [1, 2, 0.1],
    ]);
  });

  it("buildUpdateChannelOperation produces an UPDATE_FEATURE op without featureType", () => {
    const op = buildUpdateChannelOperation("op-2", "feature-1", points, values);

    expect(op).toEqual({
      operationId: "op-2",
      type: "UPDATE_FEATURE",
      payload: {
        featureId: "feature-1",
        geometry: {
          type: "LineString",
          coordinates: [
            [1, 2, 0.1],
            [3, 4, 0.2],
          ],
        },
        properties: { direction: "FORWARD", widthMeters: 2.4, speedLimitKph: 8, enabled: true },
      },
    });
  });
});
