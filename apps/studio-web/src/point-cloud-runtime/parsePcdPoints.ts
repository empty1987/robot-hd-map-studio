/**
 * 极简 PCD 解析器,只支持本仓库真实数据链路会产出的那一种形状:
 * `FIELDS x y z [intensity]`,x/y/z/intensity 都是 4 字节 float(`SIZE 4`/`TYPE F`/
 * `COUNT 1`),`DATA` 是 `ascii` 或 `binary`。这是 LIO-SAM(`pcl::PointXYZI` +
 * `savePCDFileBinary`)的原生输出格式,也是本仓库两份真实数据(GlobalMap.pcd)
 * 的实际形状——不做通用 PCD 规范的完整实现(RGB/双精度/压缩二进制等一律
 * 视为不支持,直接抛错,不静默丢字段或瞎猜)。
 *
 * 用途:M0-6 流式八叉树在没有手动缩放靠近时,LOD 屏幕空间误差算法只挑一小部分
 * 节点渲染(见 SceneCanvas.tsx 里 FULL_LOAD_MAX_POINTS 的注释),对本仓库常见的
 * 百万级真实园区扫描反而不如直接整体渲染。点数不超过阈值时,manifest 带
 * rawPointsUri,前端用这个解析器直接把原始点云整体读成 Float32Array,不经过
 * PotreeConverter 的流式八叉树。
 */

export interface ParsedPcdPoints {
  /** 长度 = pointCount * 3,交错排列 [x0,y0,z0,x1,y1,z1,...]。 */
  positions: Float32Array;
  /** 长度 = pointCount;PCD 里没有 intensity 字段时为 null。 */
  intensity: Float32Array | null;
  pointCount: number;
}

const FLOAT_BYTES = 4;

/** PCD 头部一个字段的元信息:名字 + 在每个点记录里的字节偏移。 */
interface FieldOffset {
  name: string;
  byteOffset: number;
}

interface PcdHeader {
  fieldOffsets: FieldOffset[];
  pointStride: number;
  pointCount: number;
  dataMode: "ascii" | "binary";
  /** DATA 那一行结束后,紧跟数据体的起始字节偏移(相对整个 buffer)。 */
  dataStartByteOffset: number;
}

/** 解析失败(字段缺失、类型不受支持、DATA 编码不支持等)统一抛这个,带清晰原因。 */
export class UnsupportedPcdFormatError extends Error {}

function parseHeader(buffer: ArrayBuffer): PcdHeader {
  // 头部是纯 ASCII 文本,逐行读到 DATA 那一行为止;用 Uint8Array 手动找换行符,
  // 避免把整个二进制 payload 都喂给 TextDecoder。
  const bytes = new Uint8Array(buffer);
  const lines: string[] = [];
  let cursor = 0;
  let dataLineByteEnd = -1;
  while (cursor < bytes.length) {
    const newlineIndex = bytes.indexOf(0x0a, cursor);
    if (newlineIndex === -1) {
      throw new UnsupportedPcdFormatError("PCD 文件在找到 DATA 行之前就结束了");
    }
    const line = new TextDecoder("ascii")
      .decode(bytes.subarray(cursor, newlineIndex))
      .trim();
    lines.push(line);
    cursor = newlineIndex + 1;
    if (line.startsWith("DATA")) {
      dataLineByteEnd = cursor;
      break;
    }
  }
  if (dataLineByteEnd === -1) {
    throw new UnsupportedPcdFormatError("PCD 文件缺少 DATA 行");
  }

  const fields = requireHeaderTokens(lines, "FIELDS");
  const sizes = requireHeaderTokens(lines, "SIZE");
  const types = requireHeaderTokens(lines, "TYPE");
  const counts = requireHeaderTokens(lines, "COUNT");
  const pointsLine = lines.find((line) => line.startsWith("POINTS"));
  const dataLine = lines.find((line) => line.startsWith("DATA"));
  if (!pointsLine || !dataLine) {
    throw new UnsupportedPcdFormatError("PCD 头部缺少 POINTS 或 DATA 字段");
  }
  const pointCount = Number.parseInt(pointsLine.split(/\s+/)[1] ?? "", 10);
  if (!Number.isInteger(pointCount) || pointCount < 0) {
    throw new UnsupportedPcdFormatError(`POINTS 字段非法: "${pointsLine}"`);
  }

  if (fields.length !== sizes.length || fields.length !== types.length ||
      fields.length !== counts.length) {
    throw new UnsupportedPcdFormatError("FIELDS/SIZE/TYPE/COUNT 长度不一致");
  }

  const fieldOffsets: FieldOffset[] = [];
  let pointStride = 0;
  for (let i = 0; i < fields.length; i += 1) {
    const size = Number.parseInt(sizes[i]!, 10);
    const type = types[i]!;
    const count = Number.parseInt(counts[i]!, 10);
    if (size !== FLOAT_BYTES || type !== "F" || count !== 1) {
      throw new UnsupportedPcdFormatError(
        `不支持的字段类型: ${fields[i]} (SIZE ${sizes[i]} TYPE ${types[i]} COUNT ${counts[i]}),` +
          "只支持 4 字节单精度浮点、COUNT=1",
      );
    }
    fieldOffsets.push({ name: fields[i]!, byteOffset: pointStride });
    pointStride += FLOAT_BYTES;
  }

  const dataMode = dataLine.split(/\s+/)[1];
  if (dataMode !== "ascii" && dataMode !== "binary") {
    throw new UnsupportedPcdFormatError(
      `不支持的 DATA 编码: "${dataMode}",只支持 ascii/binary`,
    );
  }

  return {
    fieldOffsets,
    pointStride,
    pointCount,
    dataMode,
    dataStartByteOffset: dataLineByteEnd,
  };
}

function requireHeaderTokens(lines: string[], key: string): string[] {
  const line = lines.find((candidate) => candidate.startsWith(key));
  if (!line) {
    throw new UnsupportedPcdFormatError(`PCD 头部缺少 ${key} 字段`);
  }
  return line.split(/\s+/).slice(1);
}

function requireXyzOffsets(header: PcdHeader): { x: number; y: number; z: number } {
  const byName = new Map(header.fieldOffsets.map((field) => [field.name, field.byteOffset]));
  const x = byName.get("x");
  const y = byName.get("y");
  const z = byName.get("z");
  if (x === undefined || y === undefined || z === undefined) {
    throw new UnsupportedPcdFormatError("PCD 缺少 x/y/z 字段");
  }
  return { x, y, z };
}

/** 把整份 PCD 文件(ArrayBuffer)解析成扁平的 positions/intensity 数组。 */
export function parsePcdPoints(buffer: ArrayBuffer): ParsedPcdPoints {
  const header = parseHeader(buffer);
  const { x: xOffset, y: yOffset, z: zOffset } = requireXyzOffsets(header);
  const intensityOffset = header.fieldOffsets.find(
    (field) => field.name === "intensity",
  )?.byteOffset;

  const positions = new Float32Array(header.pointCount * 3);
  const intensity = intensityOffset === undefined ? null : new Float32Array(header.pointCount);

  if (header.dataMode === "binary") {
    const view = new DataView(buffer, header.dataStartByteOffset);
    for (let i = 0; i < header.pointCount; i += 1) {
      const recordOffset = i * header.pointStride;
      positions[i * 3] = view.getFloat32(recordOffset + xOffset, true);
      positions[i * 3 + 1] = view.getFloat32(recordOffset + yOffset, true);
      positions[i * 3 + 2] = view.getFloat32(recordOffset + zOffset, true);
      if (intensity && intensityOffset !== undefined) {
        intensity[i] = view.getFloat32(recordOffset + intensityOffset, true);
      }
    }
  } else {
    const text = new TextDecoder("ascii").decode(
      new Uint8Array(buffer, header.dataStartByteOffset),
    );
    const fieldIndexByName = new Map(
      header.fieldOffsets.map((field, index) => [field.name, index]),
    );
    const xIndex = fieldIndexByName.get("x")!;
    const yIndex = fieldIndexByName.get("y")!;
    const zIndex = fieldIndexByName.get("z")!;
    const intensityIndex = fieldIndexByName.get("intensity");

    const lines = text.split("\n");
    let parsedCount = 0;
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (line.length === 0) {
        continue;
      }
      if (parsedCount >= header.pointCount) {
        break;
      }
      const tokens = line.split(/\s+/);
      positions[parsedCount * 3] = Number.parseFloat(tokens[xIndex]!);
      positions[parsedCount * 3 + 1] = Number.parseFloat(tokens[yIndex]!);
      positions[parsedCount * 3 + 2] = Number.parseFloat(tokens[zIndex]!);
      if (intensity && intensityIndex !== undefined) {
        intensity[parsedCount] = Number.parseFloat(tokens[intensityIndex]!);
      }
      parsedCount += 1;
    }
    if (parsedCount !== header.pointCount) {
      throw new UnsupportedPcdFormatError(
        `PCD 声明 POINTS=${header.pointCount},实际只解析到 ${parsedCount} 行数据`,
      );
    }
  }

  return { positions, intensity, pointCount: header.pointCount };
}
