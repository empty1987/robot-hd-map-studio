import { createHash } from "node:crypto";
import type { ChunkManifest } from "@hdmap/contracts";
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

/**
 * 端到端处理流程:下载原始 PCD → 校验 sha256 → 解析 → 分块 →
 * 上传每个分块与 manifest.json → 回调 studio-api 写回 manifestUri。
 *
 * sha256 不一致时必须在写入任何对象之前抛出,保证不会产生半成品 manifest。
 */
export async function processAsset(
  request: ProcessAssetRequest,
  deps: ProcessAssetDeps,
): Promise<ChunkManifest> {
  const rawBuffer = await deps.storage.getObject(request.rawObjectKey);

  const actualSha256 = createHash("sha256").update(rawBuffer).digest("hex");
  if (actualSha256 !== request.expectedSha256) {
    throw new Sha256MismatchError(request.expectedSha256, actualSha256);
  }

  const points = parseAsciiPcd(rawBuffer);
  const chunks = chunkPoints(points, request.cellSizeMeters ?? 10);

  const trajectoryBuffer = await deps.storage.getObject(request.trajectoryObjectKey);
  const trajectory = JSON.parse(trajectoryBuffer.toString("utf-8"));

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
