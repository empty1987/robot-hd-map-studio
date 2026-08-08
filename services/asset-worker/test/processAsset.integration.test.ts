import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { StorageClient } from "../src/storageClient.js";
import { StudioApiClient } from "../src/studioApiClient.js";
import { processAsset } from "../src/processAsset.js";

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

    const manifest = await processAsset(
      {
        assetId: "asset-1",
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
      "asset-1",
      "s3://hdmap-point-cloud/manifests/asset-1/manifest.json",
    );

    const manifestBytes = await storage.getObject("manifests/asset-1/manifest.json");
    const persisted = JSON.parse(manifestBytes.toString("utf-8"));
    expect(persisted.chunks.length).toBe(manifest.chunks.length);
  });

  it("rejects when raw object sha256 does not match expectation", async () => {
    await expect(
      processAsset(
        {
          assetId: "asset-2",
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
});
