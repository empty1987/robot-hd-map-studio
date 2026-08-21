import { createHash } from "node:crypto";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { PointCloudManifest, TrajectoryKeyframe } from "@hdmap/contracts";
import type { PcdToLasOptions } from "./pcdToLas.js";
import type { ConvertToOctreeOptions, OctreeConversionResult, SamplingMethod } from "./convertToOctree.js";
import type { StorageClient } from "./storageClient.js";
import type { StudioApiClient } from "./studioApiClient.js";

export interface ProcessAssetRequest {
  assetId: string;
  rawObjectKey: string;
  trajectoryObjectKey: string;
  expectedSha256: string;
  srid: number;
  origin: { srid: number; x: number; y: number; z: number };
  /** 默认 "random"(转换速度优先),见 convertToOctree.ts 的说明。 */
  samplingMethod?: SamplingMethod;
}

export interface ProcessAssetDeps {
  storage: StorageClient;
  studioApi: StudioApiClient;
  pcdToLas: (options: PcdToLasOptions) => Promise<void>;
  convertToOctree: (options: ConvertToOctreeOptions) => Promise<OctreeConversionResult>;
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
 * 必须在写入任何转换产物/manifest 对象之前调用,防止半成品 manifest 被上传或回调。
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

interface PotreeMetadataBoundingBox {
  // 顶层 boundingBox 是 PotreeConverter 为建八叉树而把 X/Y/Z 填充成等长的立方体
  // (cubicAABB),不是真实点云的紧凑范围——2026-08-20 用真实千万级点云(Autzen
  // 体育场,真实高度差约 209m)实测复现:顶层 boundingBox.max.z 被填充到 5061m
  // (足足 8 倍),前端拿它算初始相机取景框住的绝大部分是空气,真实点云挤在
  // 画面一角/底部,视觉上等同于"什么都没加载出来"。真实紧凑范围要从
  // attributes 数组里 name === "position" 的条目取 min/max。
  boundingBox: { min: [number, number, number]; max: [number, number, number] };
  attributes: Array<{
    name: string;
    min: [number, number, number];
    max: [number, number, number];
  }>;
  points: number;
}

// 2026-08-20 用真实点云(GlobalMap.pcd,174 万点)实测发现:流式八叉树的屏幕空间
// 误差算法在没有手动缩放靠近时,只会挑一小部分节点渲染(哪怕把 pointBudget/
// maxNumNodesLoading 调大几十倍也不变,已用 Spector.js + 浏览器控制台实测排除
// 预算/并发限制),视觉上比同一份数据在别的工具(不走流式 LOD、直接整体渲染)
// 里稀疏得多。这套八叉树 LOD 是为"千万级"点云(M0-6 压测目标)设计的取舍,用在
// 百万级规模的真实园区扫描上反而不划算——直接整体渲染完全在现代 WebGL 能力
// 范围内。所以点数不超过这个阈值时,manifest 额外带上原始点云的预签名 URL,
// 前端跳过八叉树直接整体加载渲染;超过阈值(真正的千万级场景)才用流式 LOD。
const FULL_LOAD_MAX_POINTS = 3_000_000;

/**
 * 端到端处理流程:校验 assetId 格式 → 下载原始 PCD → 校验 sha256 → 校验 trajectory
 * 形状 → 写临时文件 → PDAL 转 LAS → PotreeConverter 转八叉树 → 上传三个产物文件 +
 * manifest.json → 回调 studio-api 写回 manifestUri。
 *
 * assetId 非法、sha256 不一致、trajectory 形状非法必须在任何转换/写入之前抛出,
 * 保证不产生半成品 manifest,也不以 manifest_uri 非空的方式回调 studio-api——
 * 校验顺序与原 M0-3 实现保持一致,只是中间的"分块"步骤换成了"PDAL+PotreeConverter
 * 转八叉树"。临时工作目录用 finally 块清理,不管成功失败都不留垃圾文件。
 */
export async function processAsset(
  request: ProcessAssetRequest,
  deps: ProcessAssetDeps,
): Promise<PointCloudManifest> {
  assertValidAssetId(request.assetId);

  const rawBuffer = await deps.storage.getObject(request.rawObjectKey);

  const actualSha256 = createHash("sha256").update(rawBuffer).digest("hex");
  if (actualSha256 !== request.expectedSha256) {
    throw new Sha256MismatchError(request.expectedSha256, actualSha256);
  }

  const trajectoryBuffer = await deps.storage.getObject(request.trajectoryObjectKey);
  const trajectory: unknown = JSON.parse(trajectoryBuffer.toString("utf-8"));
  assertValidTrajectory(trajectory);

  const workDir = await mkdtemp(join(tmpdir(), "hdmap-asset-"));
  try {
    const inputPcdPath = join(workDir, "input.pcd");
    const inputLasPath = join(workDir, "input.las");
    const octreeOutDir = join(workDir, "octree");

    await writeFile(inputPcdPath, rawBuffer);
    await deps.pcdToLas({ inputPcdPath, outputLasPath: inputLasPath });
    const { metadataPath, octreePath, hierarchyPath } = await deps.convertToOctree({
      inputLasPath,
      outputDir: octreeOutDir,
      samplingMethod: request.samplingMethod,
    });

    const potreeMetadata = JSON.parse(
      await readFile(metadataPath, "utf-8"),
    ) as PotreeMetadataBoundingBox;
    const positionAttribute = potreeMetadata.attributes.find(
      (attribute) => attribute.name === "position",
    );
    if (!positionAttribute) {
      throw new Error("PotreeConverter metadata.json 缺少 position 属性,无法确定真实点云范围");
    }
    const boundingBox: [number, number, number, number, number, number] = [
      ...positionAttribute.min,
      ...positionAttribute.max,
    ];

    const potreeKeyPrefix = `manifests/${request.assetId}/potree`;
    const [metadataBuf, octreeBuf, hierarchyBuf] = await Promise.all([
      readFile(metadataPath),
      readFile(octreePath),
      readFile(hierarchyPath),
    ]);
    await deps.storage.putObject(
      `${potreeKeyPrefix}/metadata.json`, metadataBuf, "application/json",
    );
    await deps.storage.putObject(
      `${potreeKeyPrefix}/octree.bin`, octreeBuf, "application/octet-stream",
    );
    await deps.storage.putObject(
      `${potreeKeyPrefix}/hierarchy.bin`, hierarchyBuf, "application/octet-stream",
    );

    const pointCount = potreeMetadata.points;
    const manifest: PointCloudManifest = {
      pointCloudAssetId: request.assetId,
      srid: request.srid,
      origin: request.origin,
      boundingBox,
      pointCount,
      rawPointsUri:
        pointCount <= FULL_LOAD_MAX_POINTS ? deps.storage.objectUri(request.rawObjectKey) : null,
      potree: {
        metadataUri: deps.storage.objectUri(`${potreeKeyPrefix}/metadata.json`),
        octreeUri: deps.storage.objectUri(`${potreeKeyPrefix}/octree.bin`),
        hierarchyUri: deps.storage.objectUri(`${potreeKeyPrefix}/hierarchy.bin`),
      },
      trajectory,
    };

    const manifestKey = `manifests/${request.assetId}/manifest.json`;
    await deps.storage.putObject(
      manifestKey, Buffer.from(JSON.stringify(manifest), "utf-8"), "application/json",
    );
    const manifestUri = deps.storage.objectUri(manifestKey);

    await deps.studioApi.updateAssetManifest(request.assetId, manifestUri);

    return manifest;
  } finally {
    await rm(workDir, { recursive: true, force: true });
  }
}
