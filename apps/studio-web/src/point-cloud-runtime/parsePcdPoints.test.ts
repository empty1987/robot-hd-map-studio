import { describe, expect, it } from "vitest";
import { parsePcdPoints, UnsupportedPcdFormatError } from "./parsePcdPoints.js";

function textToBuffer(text: string): ArrayBuffer {
  return new TextEncoder().encode(text).buffer as ArrayBuffer;
}

function buildBinaryPcd(
  header: string,
  points: Array<{ x: number; y: number; z: number; intensity?: number }>,
  fieldsPerPoint: number,
): ArrayBuffer {
  const headerBytes = new TextEncoder().encode(header);
  const bodyBytes = new Float32Array(points.length * fieldsPerPoint);
  points.forEach((point, index) => {
    const base = index * fieldsPerPoint;
    bodyBytes[base] = point.x;
    bodyBytes[base + 1] = point.y;
    bodyBytes[base + 2] = point.z;
    if (fieldsPerPoint === 4) {
      bodyBytes[base + 3] = point.intensity ?? 0;
    }
  });
  const buffer = new ArrayBuffer(headerBytes.length + bodyBytes.byteLength);
  new Uint8Array(buffer, 0, headerBytes.length).set(headerBytes);
  new Uint8Array(buffer, headerBytes.length).set(new Uint8Array(bodyBytes.buffer));
  return buffer;
}

describe("parsePcdPoints", () => {
  it("parses a binary PCD with x/y/z/intensity", () => {
    const header =
      "# .PCD v0.7\nVERSION 0.7\nFIELDS x y z intensity\nSIZE 4 4 4 4\nTYPE F F F F\n" +
      "COUNT 1 1 1 1\nWIDTH 2\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 2\nDATA binary\n";
    const buffer = buildBinaryPcd(
      header,
      [
        { x: 1, y: 2, z: 3, intensity: 10 },
        { x: 4, y: 5, z: 6, intensity: 20 },
      ],
      4,
    );

    const result = parsePcdPoints(buffer);

    expect(result.pointCount).toBe(2);
    expect(Array.from(result.positions)).toEqual([1, 2, 3, 4, 5, 6]);
    expect(result.intensity && Array.from(result.intensity)).toEqual([10, 20]);
  });

  it("parses a binary PCD without intensity (intensity is null)", () => {
    const header =
      "VERSION 0.7\nFIELDS x y z\nSIZE 4 4 4\nTYPE F F F\nCOUNT 1 1 1\n" +
      "WIDTH 1\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 1\nDATA binary\n";
    const buffer = buildBinaryPcd(header, [{ x: 7, y: 8, z: 9 }], 3);

    const result = parsePcdPoints(buffer);

    expect(result.pointCount).toBe(1);
    expect(Array.from(result.positions)).toEqual([7, 8, 9]);
    expect(result.intensity).toBeNull();
  });

  it("parses an ASCII PCD", () => {
    const text =
      "VERSION 0.7\nFIELDS x y z intensity\nSIZE 4 4 4 4\nTYPE F F F F\n" +
      "COUNT 1 1 1 1\nWIDTH 2\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 2\nDATA ascii\n" +
      "1 2 3 10\n4 5 6 20\n";

    const result = parsePcdPoints(textToBuffer(text));

    expect(result.pointCount).toBe(2);
    expect(Array.from(result.positions)).toEqual([1, 2, 3, 4, 5, 6]);
    expect(result.intensity && Array.from(result.intensity)).toEqual([10, 20]);
  });

  it("throws UnsupportedPcdFormatError when x/y/z fields are missing", () => {
    const text =
      "VERSION 0.7\nFIELDS a b c\nSIZE 4 4 4\nTYPE F F F\nCOUNT 1 1 1\n" +
      "WIDTH 1\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 1\nDATA ascii\n1 2 3\n";

    expect(() => parsePcdPoints(textToBuffer(text))).toThrow(UnsupportedPcdFormatError);
  });

  it("throws UnsupportedPcdFormatError for unsupported field width (e.g. double intensity)", () => {
    const text =
      "VERSION 0.7\nFIELDS x y z intensity\nSIZE 4 4 4 8\nTYPE F F F F\n" +
      "COUNT 1 1 1 1\nWIDTH 1\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 1\nDATA ascii\n" +
      "1 2 3 10\n";

    expect(() => parsePcdPoints(textToBuffer(text))).toThrow(UnsupportedPcdFormatError);
  });

  it("throws UnsupportedPcdFormatError for unsupported DATA encoding", () => {
    const text =
      "VERSION 0.7\nFIELDS x y z\nSIZE 4 4 4\nTYPE F F F\nCOUNT 1 1 1\n" +
      "WIDTH 1\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 1\nDATA compressed\nxxx";

    expect(() => parsePcdPoints(textToBuffer(text))).toThrow(UnsupportedPcdFormatError);
  });

  it("throws UnsupportedPcdFormatError when ASCII body has fewer lines than declared POINTS", () => {
    const text =
      "VERSION 0.7\nFIELDS x y z\nSIZE 4 4 4\nTYPE F F F\nCOUNT 1 1 1\n" +
      "WIDTH 2\nHEIGHT 1\nVIEWPOINT 0 0 0 1 0 0 0\nPOINTS 2\nDATA ascii\n1 2 3\n";

    expect(() => parsePcdPoints(textToBuffer(text))).toThrow(UnsupportedPcdFormatError);
  });
});
