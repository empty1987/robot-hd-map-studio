import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { StorageClient } from "../src/storageClient.js";
import { StudioApiClient } from "../src/studioApiClient.js";
import {
  processAsset,
  InvalidAssetIdError,
  InvalidTrajectoryError,
} from "../src/processAsset.js";

let minioContainer: StartedTestContainer;
let storage: StorageClient;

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

  // 通过 AWS SDK 直接创建桶(MinIO 兼容 S3 CreateBucket)。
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
  it("uploads chunks + manifest and calls back studioApi with manifestUri", async () => {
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
      { storage, studioApi: fakeStudioApi },
    );

    expect(manifest.chunks.length).toBeGreaterThan(0);
    expect(manifest.trajectory).toHaveLength(2);
    expect(updateAssetManifest).toHaveBeenCalledWith(
      assetId,
      `s3://hdmap-point-cloud/manifests/${assetId}/manifest.json`,
    );

    const manifestBytes = await storage.getObject(`manifests/${assetId}/manifest.json`);
    const persisted = JSON.parse(manifestBytes.toString("utf-8"));
    expect(persisted.chunks.length).toBe(manifest.chunks.length);
  });

  it("rejects when raw object sha256 does not match expectation", async () => {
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
        { storage, studioApi: { updateAssetManifest: vi.fn() } as unknown as StudioApiClient },
      ),
    ).rejects.toThrow(/sha256 mismatch/i);
  });

  it("rejects invalid assetId before any I/O (no storage/studioApi calls)", async () => {
    const getObject = vi.spyOn(storage, "getObject");
    const updateAssetManifest = vi.fn();
    const fakeStudioApi = { updateAssetManifest } as unknown as StudioApiClient;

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
        { storage, studioApi: fakeStudioApi },
      ),
    ).rejects.toBeInstanceOf(InvalidAssetIdError);

    // 断言校验发生在任何 I/O 之前:既没有读取 MinIO 对象,也没有回调 studio-api。
    expect(getObject).not.toHaveBeenCalled();
    expect(updateAssetManifest).not.toHaveBeenCalled();
    getObject.mockRestore();
  });

  it("rejects malformed trajectory JSON before upload/callback", async () => {
    const assetId = "33333333-3333-4333-8333-333333333333";
    const trajectoryKey = `raw/${assetId}-bad-trajectory.json`;
    // 写入一份形状非法的 trajectory(缺少 headingDeg/timestamp,position 长度不对)。
    await storage.putObject(
      trajectoryKey,
      Buffer.from(JSON.stringify([{ sequence: 0, position: [0, 0] }]), "utf-8"),
      "application/json",
    );

    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const updateAssetManifest = vi.fn();
    const fakeStudioApi = { updateAssetManifest } as unknown as StudioApiClient;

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
        { storage, studioApi: fakeStudioApi },
      ),
    ).rejects.toBeInstanceOf(InvalidTrajectoryError);

    // 断言 manifest 未被上传,studio-api 未被回调(不会产生半成品 manifest)。
    await expect(
      storage.getObject(`manifests/${assetId}/manifest.json`),
    ).rejects.toBeTruthy();
    expect(updateAssetManifest).not.toHaveBeenCalled();
  });
});
