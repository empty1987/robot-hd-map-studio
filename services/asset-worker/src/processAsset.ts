import { createHash } from "node:crypto";
import type { ChunkManifest, TrajectoryKeyframe } from "@hdmap/contracts";
import { chunkPoints } from "./chunking.js";
import { parseAsciiPcd } from "./pcdParser.js";
import type { StorageClient } from "./storageClient.js";
import type { StudioApiClient } from "./studioApiClient.js";

export interface ProcessAssetRequest {
  assetId: string;
  rawObjectKey: string;
  trajectoryObjectKey: string;
  expectedSha256: string;
  srid: number;
  origin: { srid: number; x: number; y: number; z: number };
  cellSizeMeters?: number;
}

export interface ProcessAssetDeps {
  storage: StorageClient;
  studioApi: StudioApiClient;
}

export class Sha256MismatchError extends Error {
  constructor(expected: string, actual: string) {
    super(`sha256 mismatch: expected ${expected}, got ${actual}`);
  }
}

/** assetId 格式非法(非 UUID 形状)时抛出,必须在任何 I/O 之前校验并抛出。 */
export class InvalidAssetIdError extends Error {
  constructor(assetId: string) {
    super(`invalid assetId: expected UUID format, got "${assetId}"`);
  }
}

/** trajectory JSON 不满足 TrajectoryKeyframe[] 契约形状时抛出。 */
export class InvalidTrajectoryError extends Error {
  constructor(reason: string) {
    super(`invalid trajectory payload: ${reason}`);
  }
}

// RFC 4122 通用 UUID 形状(不强制校验 version/variant 半字节),
// 与 studio-api OpenAPI 契约中 PointCloudAsset.id 的 `format: uuid` 保持一致的宽松匹配。
const UUID_SHAPE_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** 校验 assetId 是否为合法 UUID 形状,非法则抛出 InvalidAssetIdError。 */
function assertValidAssetId(assetId: string): void {
  if (typeof assetId !== "string" || !UUID_SHAPE_PATTERN.test(assetId)) {
    throw new InvalidAssetIdError(assetId);
  }
}

/** 判断单个元素是否符合 TrajectoryKeyframe 契约形状(sequence/position/headingDeg/timestamp)。 */
function isTrajectoryKeyframe(value: unknown): value is TrajectoryKeyframe {
  if (typeof value !== "object" || value === null) {
    return false;
  }
  const candidate = value as Record<string, unknown>;
  return (
    typeof candidate.sequence === "number" &&
    Array.isArray(candidate.position) &&
    candidate.position.length === 3 &&
    candidate.position.every((coordinate) => typeof coordinate === "number") &&
    typeof candidate.headingDeg === "number" &&
    typeof candidate.timestamp === "string"
  );
}

/**
 * 校验解析出的 trajectory JSON 是否满足 TrajectoryKeyframe[] 契约形状。
 * 必须在写入任何分块/manifest 对象之前调用,防止半成品 manifest 被上传或回调。
 */
function assertValidTrajectory(
  trajectory: unknown,
): asserts trajectory is TrajectoryKeyframe[] {
  if (!Array.isArray(trajectory)) {
    throw new InvalidTrajectoryError("trajectory 必须是数组");
  }
  trajectory.forEach((item, index) => {
    if (!isTrajectoryKeyframe(item)) {
      throw new InvalidTrajectoryError(
        `第 ${index} 个元素不符合 TrajectoryKeyframe 格式(需要 sequence/position[3]/headingDeg/timestamp)`,
      );
    }
  });
}

/**
 * 端到端处理流程:校验 assetId 格式 → 下载原始 PCD → 校验 sha256 → 解析 → 分块 →
 * 校验 trajectory 形状 → 上传每个分块与 manifest.json → 回调 studio-api 写回 manifestUri。
 *
 * assetId 非法、sha256 不一致、trajectory 形状非法时必须在写入任何对象之前抛出,
 * 保证不会产生半成品 manifest,也不会以 manifest_uri 非空的方式回调 studio-api。
 */
export async function processAsset(
  request: ProcessAssetRequest,
  deps: ProcessAssetDeps,
): Promise<ChunkManifest> {
  assertValidAssetId(request.assetId);

  const rawBuffer = await deps.storage.getObject(request.rawObjectKey);

  const actualSha256 = createHash("sha256").update(rawBuffer).digest("hex");
  if (actualSha256 !== request.expectedSha256) {
    throw new Sha256MismatchError(request.expectedSha256, actualSha256);
  }

  const points = parseAsciiPcd(rawBuffer);
  const chunks = chunkPoints(points, request.cellSizeMeters ?? 10);

  const trajectoryBuffer = await deps.storage.getObject(request.trajectoryObjectKey);
  const trajectory: unknown = JSON.parse(trajectoryBuffer.toString("utf-8"));
  assertValidTrajectory(trajectory);

  const chunkDescriptors = await Promise.all(
    chunks.map(async (chunk) => {
      const key = `manifests/${request.assetId}/${chunk.chunkId}.bin`;
      await deps.storage.putObject(
        key,
        Buffer.from(chunk.points.buffer, chunk.points.byteOffset, chunk.points.byteLength),
        "application/octet-stream",
      );
      return {
        chunkId: chunk.chunkId,
        lod: chunk.lod,
        boundingBox: chunk.boundingBox,
        pointCount: chunk.pointCount,
        uri: deps.storage.objectUri(key),
      };
    }),
  );

  const manifest: ChunkManifest = {
    pointCloudAssetId: request.assetId,
    srid: request.srid,
    origin: request.origin,
    chunks: chunkDescriptors,
    trajectory,
  };

  const manifestKey = `manifests/${request.assetId}/manifest.json`;
  await deps.storage.putObject(
    manifestKey,
    Buffer.from(JSON.stringify(manifest), "utf-8"),
    "application/json",
  );
  const manifestUri = deps.storage.objectUri(manifestKey);

  await deps.studioApi.updateAssetManifest(request.assetId, manifestUri);

  return manifest;
}
