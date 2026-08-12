import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import {
  CreateBucketCommand,
  HeadBucketCommand,
  PutObjectCommand,
  S3Client,
} from "@aws-sdk/client-s3";

const scriptDir = dirname(fileURLToPath(import.meta.url));
const fixtureDir = join(scriptDir, "..", "docs", "fixtures", "demo-park-a");

const STUDIO_API_URL = process.env.STUDIO_API_URL ?? "http://localhost:8080";
const ASSET_WORKER_URL = process.env.ASSET_WORKER_URL ?? "http://localhost:4000";
const MINIO_ENDPOINT = process.env.MINIO_ENDPOINT ?? "http://localhost:9000";
const MINIO_ACCESS_KEY = process.env.MINIO_ROOT_USER ?? "hdmap_minio";
const MINIO_SECRET_KEY = process.env.MINIO_ROOT_PASSWORD ?? "hdmap_minio_dev_password";
const MINIO_BUCKET = process.env.MINIO_BUCKET ?? "hdmap-point-cloud";

async function ensureBucket(client: S3Client): Promise<void> {
  try {
    await client.send(new HeadBucketCommand({ Bucket: MINIO_BUCKET }));
  } catch {
    await client.send(new CreateBucketCommand({ Bucket: MINIO_BUCKET }));
  }
}

async function issueToken(subject: string, roles: string[]): Promise<string> {
  const response = await fetch(`${STUDIO_API_URL}/api/v1/dev/tokens`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ subject, roles }),
  });
  if (!response.ok) {
    throw new Error(`Failed to obtain dev token: ${response.status}`);
  }
  const body = (await response.json()) as { token: string };
  return body.token;
}

async function apiPost<T>(path: string, token: string, body: unknown): Promise<T> {
  const response = await fetch(`${STUDIO_API_URL}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    const text = await response.text();
    throw new Error(`POST ${path} failed: ${response.status} ${text}`);
  }
  return (await response.json()) as T;
}

async function main(): Promise<void> {
  const s3 = new S3Client({
    endpoint: MINIO_ENDPOINT,
    region: "us-east-1",
    forcePathStyle: true,
    credentials: { accessKeyId: MINIO_ACCESS_KEY, secretAccessKey: MINIO_SECRET_KEY },
  });
  await ensureBucket(s3);

  const pcdBuffer = readFileSync(join(fixtureDir, "point-cloud.pcd"));
  const trajectoryBuffer = readFileSync(join(fixtureDir, "trajectory.json"));
  const sha256 = createHash("sha256").update(pcdBuffer).digest("hex");

  const rawKey = "raw/demo-park-a/point-cloud.pcd";
  const trajectoryKey = "raw/demo-park-a/trajectory.json";
  await s3.send(new PutObjectCommand({ Bucket: MINIO_BUCKET, Key: rawKey, Body: pcdBuffer }));
  await s3.send(
    new PutObjectCommand({ Bucket: MINIO_BUCKET, Key: trajectoryKey, Body: trajectoryBuffer }),
  );

  const workerToken = await issueToken("seed-script", ["SYSTEM_WORKER"]);

  const project = await apiPost<{ id: string }>("/api/v1/map-projects", workerToken, {
    siteId: "demo-park-a",
    robotModel: "security-rover-v1",
    srid: 4547,
    origin: { srid: 4547, x: 0, y: 0, z: 0 },
  });

  const session = await apiPost<{ id: string }>(
    `/api/v1/map-projects/${project.id}/sessions`,
    workerToken,
    { createdBy: "seed-script" },
  );

  const asset = await apiPost<{ id: string }>("/api/v1/gateway/assets", workerToken, {
    sessionId: session.id,
    sha256,
    rawUri: `s3://${MINIO_BUCKET}/${rawKey}`,
    srid: 4547,
    origin: { srid: 4547, x: 0, y: 0, z: 0 },
    capturedAt: "2026-08-11T00:00:00Z",
  });

  const processResponse = await fetch(`${ASSET_WORKER_URL}/internal/process-asset`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      assetId: asset.id,
      rawObjectKey: rawKey,
      trajectoryObjectKey: trajectoryKey,
      expectedSha256: sha256,
      srid: 4547,
      origin: { srid: 4547, x: 0, y: 0, z: 0 },
      // 默认格网(10 米)会把这份夹具切成 10 个 chunk,超过前端单层八叉树
      // 8 子节点上限(buildOctreeGeometry 会直接拒绝渲染)。20 米格网让这份
      // 固定几何形状稳定产出 6 个 chunk;见
      // scripts/fixtures/demoFixtureChunking.test.ts 的回归测试。
      cellSizeMeters: 20,
    }),
  });
  if (!processResponse.ok) {
    throw new Error(`asset-worker processing failed: ${processResponse.status}`);
  }

  const viewerToken = await issueToken("demo-viewer", ["MAP_EDITOR"]);

  console.log(`PROJECT_ID=${project.id}`);
  console.log(`SESSION_ID=${session.id}`);
  console.log(`ASSET_ID=${asset.id}`);
  console.log(`VIEWER_URL=http://localhost:5173/session/${session.id}?token=${viewerToken}`);
}

main().catch((error: unknown) => {
  console.error(error);
  process.exit(1);
});
