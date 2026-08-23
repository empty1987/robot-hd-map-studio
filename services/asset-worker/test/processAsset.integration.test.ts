import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { mkdir, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { StorageClient } from "../src/storageClient.js";
import { StudioApiClient } from "../src/studioApiClient.js";
import type { PcdToLasOptions } from "../src/pcdToLas.js";
import type { ConvertToOctreeOptions, OctreeConversionResult } from "../src/convertToOctree.js";
import {
  processAsset,
  InvalidAssetIdError,
  InvalidTrajectoryError,
} from "../src/processAsset.js";

let minioContainer: StartedTestContainer;
let storage: StorageClient;

/**
 * fake pcdToLas:不调用真实 PDAL,只在 outputLasPath 写一个占位文件,
 * 证明"这一步被正确调用、路径拼接正确"即可——真实转换正确性由 Task 2 的
 * pcdToLas 单元测试 + 后续人工 runbook 覆盖,这里只测编排逻辑。
 */
async function fakePcdToLas(options: PcdToLasOptions): Promise<void> {
  writeFileSync(options.outputLasPath, "fake-las-content");
}

/**
 * fake convertToOctree:写出一份最小但形状合法的 metadata.json(processAsset 需要
 * 读取其中的 boundingBox),以及占位的 octree.bin/hierarchy.bin。
 *
 * 顶层 boundingBox 与 attributes[position] 的 min/max 故意写成不同的值——
 * 2026-08-20 用真实千万级点云实测发现:PotreeConverter 顶层 boundingBox 是
 * 建八叉树用的立方体填充范围,不是真实数据范围(真实数据的 Z 轴被填充放大了
 * 8 倍,导致前端初始相机对着一大片空气,视觉上等同于"点云没加载出来")。
 * processAsset 必须从 attributes[position] 取真实紧凑范围,这两组值不同才能
 * 让测试真正证明代码没有退回去读错的那个字段。
 */
async function fakeConvertToOctree(options: ConvertToOctreeOptions): Promise<OctreeConversionResult> {
  await new Promise<void>((resolve, reject) => {
    mkdir(options.outputDir, { recursive: true }, (err) => (err ? reject(err) : resolve()));
  });
  const metadataPath = join(options.outputDir, "metadata.json");
  const octreePath = join(options.outputDir, "octree.bin");
  const hierarchyPath = join(options.outputDir, "hierarchy.bin");
  writeFileSync(
    metadataPath,
    JSON.stringify({
      boundingBox: { min: [-9, -9, -9], max: [9, 9, 9] },
      attributes: [{ name: "position", min: [0, 0, 0], max: [1, 1, 1] }],
      points: 2,
    }),
  );
  writeFileSync(octreePath, "fake-octree-content");
  writeFileSync(hierarchyPath, "fake-hierarchy-content");
  return { metadataPath, octreePath, hierarchyPath };
}

beforeAll(async () => {
  minioContainer = await new GenericContainer("minio/minio:RELEASE.2024-08-29T01-40-52Z")
    .withCommand(["server", "/data"])
    .withEnvironment({ MINIO_ROOT_USER: "test", MINIO_ROOT_PASSWORD: "test12345" })
    .withExposedPorts(9000)
    .start();

  const endpoint = `http://${minioContainer.getHost()}:${minioContainer.getMappedPort(9000)}`;
  storage = new StorageClient({
    endpoint,
    accessKeyId: "test",
    secretAccessKey: "test12345",
    bucket: "hdmap-point-cloud",
  });

  const { S3Client, CreateBucketCommand } = await import("@aws-sdk/client-s3");
  const admin = new S3Client({
    endpoint,
    region: "us-east-1",
    forcePathStyle: true,
    credentials: { accessKeyId: "test", secretAccessKey: "test12345" },
  });
  await admin.send(new CreateBucketCommand({ Bucket: "hdmap-point-cloud" }));

  const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
  const trajectoryPath = fileURLToPath(new URL("./fixtures/tiny-trajectory.json", import.meta.url));
  await storage.putObject("raw/tiny-cube.pcd", readFileSync(pcdPath), "text/plain");
  await storage.putObject(
    "raw/tiny-trajectory.json", readFileSync(trajectoryPath), "application/json",
  );
}, 120_000);

afterAll(async () => {
  await minioContainer.stop();
});

describe("processAsset", () => {
  it("uploads potree files + manifest and calls back studioApi with manifestUri", async () => {
    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const updateAssetManifest = vi.fn().mockResolvedValue(undefined);
    const fakeStudioApi = { updateAssetManifest } as unknown as StudioApiClient;

    const assetId = "11111111-1111-4111-8111-111111111111";
    const manifest = await processAsset(
      {
        assetId,
        rawObjectKey: "raw/tiny-cube.pcd",
        trajectoryObjectKey: "raw/tiny-trajectory.json",
        expectedSha256,
        srid: 4547,
        origin: { srid: 4547, x: 0, y: 0, z: 0 },
      },
      {
        storage,
        studioApi: fakeStudioApi,
        pcdToLas: fakePcdToLas,
        convertToOctree: fakeConvertToOctree,
      },
    );

    expect(manifest.boundingBox).toEqual([0, 0, 0, 1, 1, 1]);
    expect(manifest.pointCount).toBe(2);
    expect(manifest.rawPointsUri).toBe("s3://hdmap-point-cloud/raw/tiny-cube.pcd");
    expect(manifest.potree.metadataUri).toBe(
      `s3://hdmap-point-cloud/manifests/${assetId}/potree/metadata.json`,
    );
    expect(manifest.potree.octreeUri).toBe(
      `s3://hdmap-point-cloud/manifests/${assetId}/potree/octree.bin`,
    );
    expect(manifest.potree.hierarchyUri).toBe(
      `s3://hdmap-point-cloud/manifests/${assetId}/potree/hierarchy.bin`,
    );
    expect(manifest.trajectory).toHaveLength(2);
    expect(updateAssetManifest).toHaveBeenCalledWith(
      assetId,
      `s3://hdmap-point-cloud/manifests/${assetId}/manifest.json`,
    );

    const manifestBytes = await storage.getObject(`manifests/${assetId}/manifest.json`);
    const persisted = JSON.parse(manifestBytes.toString("utf-8"));
    expect(persisted.potree.metadataUri).toBe(manifest.potree.metadataUri);

    const octreeBytes = await storage.getObject(`manifests/${assetId}/potree/octree.bin`);
    expect(octreeBytes.toString("utf-8")).toBe("fake-octree-content");
  });

  it("rejects when raw object sha256 does not match expectation, before any conversion", async () => {
    const pcdToLas = vi.fn();
    const convertToOctree = vi.fn();

    await expect(
      processAsset(
        {
          assetId: "22222222-2222-4222-8222-222222222222",
          rawObjectKey: "raw/tiny-cube.pcd",
          trajectoryObjectKey: "raw/tiny-trajectory.json",
          expectedSha256: "0".repeat(64),
          srid: 4547,
          origin: { srid: 4547, x: 0, y: 0, z: 0 },
        },
        {
          storage,
          studioApi: { updateAssetManifest: vi.fn() } as unknown as StudioApiClient,
          pcdToLas,
          convertToOctree,
        },
      ),
    ).rejects.toThrow(/sha256 mismatch/i);

    expect(pcdToLas).not.toHaveBeenCalled();
    expect(convertToOctree).not.toHaveBeenCalled();
  });

  it("rejects invalid assetId before any I/O (no storage/studioApi/conversion calls)", async () => {
    const getObject = vi.spyOn(storage, "getObject");
    const updateAssetManifest = vi.fn();
    const pcdToLas = vi.fn();
    const convertToOctree = vi.fn();

    await expect(
      processAsset(
        {
          assetId: "not-a-uuid",
          rawObjectKey: "raw/tiny-cube.pcd",
          trajectoryObjectKey: "raw/tiny-trajectory.json",
          expectedSha256: "0".repeat(64),
          srid: 4547,
          origin: { srid: 4547, x: 0, y: 0, z: 0 },
        },
        {
          storage,
          studioApi: { updateAssetManifest } as unknown as StudioApiClient,
          pcdToLas,
          convertToOctree,
        },
      ),
    ).rejects.toBeInstanceOf(InvalidAssetIdError);

    expect(getObject).not.toHaveBeenCalled();
    expect(updateAssetManifest).not.toHaveBeenCalled();
    expect(pcdToLas).not.toHaveBeenCalled();
    expect(convertToOctree).not.toHaveBeenCalled();
    getObject.mockRestore();
  });

  it("rejects malformed trajectory JSON before conversion/upload/callback", async () => {
    const assetId = "33333333-3333-4333-8333-333333333333";
    const trajectoryKey = `raw/${assetId}-bad-trajectory.json`;
    await storage.putObject(
      trajectoryKey,
      Buffer.from(JSON.stringify([{ sequence: 0, position: [0, 0] }]), "utf-8"),
      "application/json",
    );

    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const updateAssetManifest = vi.fn();
    const pcdToLas = vi.fn();
    const convertToOctree = vi.fn();

    await expect(
      processAsset(
        {
          assetId,
          rawObjectKey: "raw/tiny-cube.pcd",
          trajectoryObjectKey: trajectoryKey,
          expectedSha256,
          srid: 4547,
          origin: { srid: 4547, x: 0, y: 0, z: 0 },
        },
        {
          storage,
          studioApi: { updateAssetManifest } as unknown as StudioApiClient,
          pcdToLas,
          convertToOctree,
        },
      ),
    ).rejects.toBeInstanceOf(InvalidTrajectoryError);

    await expect(
      storage.getObject(`manifests/${assetId}/manifest.json`),
    ).rejects.toBeTruthy();
    expect(updateAssetManifest).not.toHaveBeenCalled();
    expect(pcdToLas).not.toHaveBeenCalled();
    expect(convertToOctree).not.toHaveBeenCalled();
  });

  it("cleans up its temporary working directory even when conversion fails", async () => {
    const assetId = "44444444-4444-4444-8444-444444444444";
    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const tmpDirsSeen: string[] = [];
    const trackingPcdToLas = async (options: PcdToLasOptions) => {
      tmpDirsSeen.push(dirname(options.outputLasPath));
      await fakePcdToLas(options);
    };
    const failingConvertToOctree = async (): Promise<OctreeConversionResult> => {
      throw new Error("boom");
    };

    await expect(
      processAsset(
        {
          assetId,
          rawObjectKey: "raw/tiny-cube.pcd",
          trajectoryObjectKey: "raw/tiny-trajectory.json",
          expectedSha256,
          srid: 4547,
          origin: { srid: 4547, x: 0, y: 0, z: 0 },
        },
        {
          storage,
          studioApi: { updateAssetManifest: vi.fn() } as unknown as StudioApiClient,
          pcdToLas: trackingPcdToLas,
          convertToOctree: failingConvertToOctree,
        },
      ),
    ).rejects.toThrow(/boom/);

    expect(tmpDirsSeen).toHaveLength(1);
    const { existsSync } = await import("node:fs");
    expect(existsSync(tmpDirsSeen[0]!)).toBe(false);
  });

  it("omits rawPointsUri when point count exceeds the full-load threshold", async () => {
    const assetId = "55555555-5555-4555-8555-555555555555";
    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const hugeConvertToOctree = async (
      options: ConvertToOctreeOptions,
    ): Promise<OctreeConversionResult> => {
      const result = await fakeConvertToOctree(options);
      const metadata = JSON.parse(readFileSync(result.metadataPath, "utf-8"));
      writeFileSync(result.metadataPath, JSON.stringify({ ...metadata, points: 3_000_001 }));
      return result;
    };

    const manifest = await processAsset(
      {
        assetId,
        rawObjectKey: "raw/tiny-cube.pcd",
        trajectoryObjectKey: "raw/tiny-trajectory.json",
        expectedSha256,
        srid: 4547,
        origin: { srid: 4547, x: 0, y: 0, z: 0 },
      },
      {
        storage,
        studioApi: { updateAssetManifest: vi.fn().mockResolvedValue(undefined) } as unknown as StudioApiClient,
        pcdToLas: fakePcdToLas,
        convertToOctree: hugeConvertToOctree,
      },
    );

    expect(manifest.pointCount).toBe(3_000_001);
    expect(manifest.rawPointsUri).toBeNull();
  });
});
