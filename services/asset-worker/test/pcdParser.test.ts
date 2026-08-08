import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { parseAsciiPcd } from "../src/pcdParser.js";

const fixturePath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));

describe("parseAsciiPcd", () => {
  it("parses POINTS count and XYZ values from ASCII PCD", () => {
    const buffer = readFileSync(fixturePath);
    const points = parseAsciiPcd(buffer);

    expect(points.length).toBe(8 * 3);
    expect(Array.from(points.slice(0, 3))).toEqual([0, 0, 0]);
    expect(Array.from(points.slice(-3))).toEqual([1, 1, 1]);
  });

  it("throws a descriptive error when DATA is not ascii", () => {
    const binaryHeader = Buffer.from(
      "VERSION 0.7\nFIELDS x y z\nPOINTS 1\nDATA binary\n",
      "utf-8",
    );
    expect(() => parseAsciiPcd(binaryHeader)).toThrow(/only ascii PCD is supported/i);
  });
});
