export interface PointChunk {
  chunkId: string;
  lod: number;
  boundingBox: [number, number, number, number, number, number];
  pointCount: number;
  points: Float32Array;
}

/**
 * 按 XY 网格把点云分块。M0 只产出单一 LOD(0);
 * 真实多级 LOD 与屏幕空间误差留待后续性能里程碑。
 */
export function chunkPoints(points: Float32Array, cellSizeMeters: number): PointChunk[] {
  const cells = new Map<string, number[]>();

  for (let i = 0; i < points.length; i += 3) {
    const x = points[i]!;
    const y = points[i + 1]!;
    const cellX = Math.floor(x / cellSizeMeters);
    const cellY = Math.floor(y / cellSizeMeters);
    const key = `${cellX}:${cellY}`;
    if (!cells.has(key)) {
      cells.set(key, []);
    }
    cells.get(key)!.push(i);
  }

  const chunks: PointChunk[] = [];
  for (const [key, indices] of cells) {
    let minX = Infinity, minY = Infinity, minZ = Infinity;
    let maxX = -Infinity, maxY = -Infinity, maxZ = -Infinity;
    const chunkPointsArray = new Float32Array(indices.length * 3);

    indices.forEach((sourceIndex, n) => {
      const x = points[sourceIndex]!;
      const y = points[sourceIndex + 1]!;
      const z = points[sourceIndex + 2]!;
      minX = Math.min(minX, x); maxX = Math.max(maxX, x);
      minY = Math.min(minY, y); maxY = Math.max(maxY, y);
      minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
      chunkPointsArray[n * 3] = x;
      chunkPointsArray[n * 3 + 1] = y;
      chunkPointsArray[n * 3 + 2] = z;
    });

    chunks.push({
      chunkId: `chunk-${key.replace(":", "-")}`,
      lod: 0,
      boundingBox: [minX, minY, minZ, maxX, maxY, maxZ],
      pointCount: indices.length,
      points: chunkPointsArray,
    });
  }

  return chunks;
}
