import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { CreateBucketCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";

const STUDIO_API_URL = process.env.STUDIO_API_URL ?? "http://localhost:8080/api/v1";
const ASSET_WORKER_URL = process.env.ASSET_WORKER_URL ?? "http://localhost:4000";
const MINIO_ENDPOINT = process.env.MINIO_ENDPOINT ?? "http://localhost:9000";
const MINIO_ACCESS_KEY = process.env.MINIO_ACCESS_KEY ?? "hdmap_minio";
const MINIO_SECRET_KEY = process.env.MINIO_SECRET_KEY ?? "hdmap_minio_dev_password";
const MINIO_BUCKET = process.env.MINIO_BUCKET ?? "hdmap-point-cloud";

const s3 = new S3Client({
  endpoint: MINIO_ENDPOINT,
  region: "us-east-1",
  forcePathStyle: true,
  credentials: { accessKeyId: MINIO_ACCESS_KEY, secretAccessKey: MINIO_SECRET_KEY },
});

async function issueToken(subject: string, roles: string[]): Promise<string> {
  const response = await fetch(`${STUDIO_API_URL}/dev/tokens`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ subject, roles }),
  });
  if (!response.ok) {
    throw new Error(`issueToken failed: HTTP ${response.status}`);
  }
  const body = (await response.json()) as { token: string };
  return body.token;
}

async function ensureBucket(): Promise<void> {
  try {
    await s3.send(new CreateBucketCommand({ Bucket: MINIO_BUCKET }));
  } catch (error) {
    // 桶已存在时 MinIO 返回 BucketAlreadyOwnedByYou,忽略即可。
    if (!(error instanceof Error) || !error.name.includes("BucketAlready")) {
      throw error;
    }
  }
}

export interface RegisteredFixture {
  sessionId: string;
  viewerToken: string;
  /**
   * 编辑锁按 JWT 的 subject 判定持有者(见 RevisionService#acquireOrRenewLock):
   * 同一 subject 重复获取视为续期,不会返回 409 LOCK_CONFLICT。因此模拟"第二个
   * 用户"的锁冲突场景必须用一个不同 subject 的 MAP_EDITOR 令牌,不能只是在另一个
   * 浏览器 context 里重放同一个 viewerToken。
   */
  viewerTokenB: string;
  wrongRoleToken: string;
  reviewerToken: string;
}

/**
 * 把 e2e/fixtures 下的合成点云 + 轨迹注册为一个可打开的会话:
 * 建项目 → 建会话 → 原始文件上传到 MinIO → 登记点云资产 →
 * 触发 asset-worker 分块(同步调用,返回时 manifest 已就绪,无需轮询)。
 */
export async function registerFixture(): Promise<RegisteredFixture> {
  await ensureBucket();

  const workerToken = await issueToken("e2e-fixture-setup", ["SYSTEM_WORKER"]);

  const projectResponse = await fetch(`${STUDIO_API_URL}/map-projects`, {
    method: "POST",
    headers: { Authorization: `Bearer ${workerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      siteId: "e2e-park",
      robotModel: "security-rover-e2e",
      srid: 4547,
      origin: { srid: 4547, x: 0, y: 0, z: 0 },
    }),
  });
  if (!projectResponse.ok) {
    throw new Error(`create project failed: HTTP ${projectResponse.status}`);
  }
  const project = (await projectResponse.json()) as { id: string };

  const sessionResponse = await fetch(`${STUDIO_API_URL}/map-projects/${project.id}/sessions`, {
    method: "POST",
    headers: { Authorization: `Bearer ${workerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({}),
  });
  if (!sessionResponse.ok) {
    throw new Error(`create session failed: HTTP ${sessionResponse.status}`);
  }
  const session = (await sessionResponse.json()) as { id: string };

  const pcdPath = fileURLToPath(new URL("./fixtures/multi-chunk-cloud.pcd", import.meta.url));
  const trajectoryPath = fileURLToPath(
    new URL("./fixtures/multi-chunk-trajectory.json", import.meta.url),
  );
  const pcdBuffer = readFileSync(pcdPath);
  const trajectoryBuffer = readFileSync(trajectoryPath);
  const sha256 = createHash("sha256").update(pcdBuffer).digest("hex");

  const rawKey = `raw/e2e/${session.id}/cloud.pcd`;
  const trajectoryKey = `raw/e2e/${session.id}/trajectory.json`;
  await s3.send(
    new PutObjectCommand({
      Bucket: MINIO_BUCKET,
      Key: rawKey,
      Body: pcdBuffer,
      ContentType: "text/plain",
    }),
  );
  await s3.send(
    new PutObjectCommand({
      Bucket: MINIO_BUCKET,
      Key: trajectoryKey,
      Body: trajectoryBuffer,
      ContentType: "application/json",
    }),
  );

  const assetResponse = await fetch(`${STUDIO_API_URL}/gateway/assets`, {
    method: "POST",
    headers: { Authorization: `Bearer ${workerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      sessionId: session.id,
      sha256,
      rawUri: `s3://${MINIO_BUCKET}/${rawKey}`,
      srid: 4547,
      origin: { srid: 4547, x: 0, y: 0, z: 0 },
      capturedAt: "2026-08-10T00:00:00Z",
    }),
  });
  if (!assetResponse.ok) {
    throw new Error(`register asset failed: HTTP ${assetResponse.status}`);
  }
  const asset = (await assetResponse.json()) as { id: string };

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
    }),
  });
  if (!processResponse.ok) {
    throw new Error(`process-asset failed: HTTP ${processResponse.status}`);
  }

  const viewerToken = await issueToken("e2e-viewer", ["MAP_EDITOR"]);
  // 与 viewerToken 同权限但 subject 不同的第二个编辑者,用于真实触发 409
  // LOCK_CONFLICT(同一 subject 重复获取只是续期,见上方接口注释)。
  const viewerTokenB = await issueToken("e2e-viewer-b", ["MAP_EDITOR"]);
  // ROBOT_GATEWAY 不在会话/manifest 读取端点允许的角色列表里,用于验证鉴权阻断。
  const wrongRoleToken = await issueToken("e2e-wrong-role", ["ROBOT_GATEWAY"]);
  // MAP_REVIEWER 能读会话/manifest,但 revision/lock 与 feature-operations 都要求
  // MAP_EDITOR——用于验证 M1-3a 的"无编辑角色仍只读,不显示编辑工具"。
  const reviewerToken = await issueToken("e2e-reviewer", ["MAP_REVIEWER"]);

  return { sessionId: session.id, viewerToken, viewerTokenB, wrongRoleToken, reviewerToken };
}
