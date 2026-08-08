/**
 * 极简 ASCII PCD 解析器,仅支持 M0 fixture 所需的 "x y z" 字段。
 * 不支持 binary/compressed DATA 段与除 x/y/z 外的字段 —— 真实点云转换交由后续
 * 引入 PDAL 等专业库处理,这里只是让分块/manifest 流程端到端跑通的最小实现。
 */
export function parseAsciiPcd(buffer: Buffer): Float32Array {
  const text = buffer.toString("utf-8");
  const lines = text.split("\n").map((line) => line.trim());

  const dataLineIndex = lines.findIndex((line) => line.startsWith("DATA"));
  if (dataLineIndex === -1) {
    throw new Error("Invalid PCD: missing DATA header");
  }
  const dataMode = lines[dataLineIndex]!.split(/\s+/)[1];
  if (dataMode !== "ascii") {
    throw new Error(`Invalid PCD: only ascii PCD is supported, got "${dataMode}"`);
  }

  const pointLines = lines
    .slice(dataLineIndex + 1)
    .filter((line) => line.length > 0);

  const points = new Float32Array(pointLines.length * 3);
  pointLines.forEach((line, i) => {
    const [x, y, z] = line.split(/\s+/).map(Number);
    points[i * 3] = x ?? 0;
    points[i * 3 + 1] = y ?? 0;
    points[i * 3 + 2] = z ?? 0;
  });

  return points;
}
