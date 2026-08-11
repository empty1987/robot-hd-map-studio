# M0-5: 端到端夹具、一键演示与文档收尾 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 创建 `scripts/` pnpm workspace 包，含确定性去标识化合成点云/轨迹夹具生成器、一键灌入编排脚本和 compose 健康检查工具；在 docker-compose.yml 中加 MinIO bucket 引导；打通根 `pnpm run demo:m0` 一键启动整条 M0 链路；M0-4 的 Playwright e2e 对全栈跑通作为 M0 退出条件验证；更新 `docs/implementation-status.md` 和 `README.md`。

**Architecture:** 夹具数据生成是纯函数（可单测，确定性无随机数），生成结果作为固定文件提交进仓库 `docs/fixtures/demo-park-a/`（蓝图 9.1 指定位置）。端到端编排脚本（有副作用：调 MinIO/API）是普通 Node/TS 脚本，通过新增的 `scripts` pnpm workspace 包运行，不依赖任何测试框架。`studio-web` 不纳入 docker-compose（M0-4 决策：Playwright `webServer` 配置自动启动 dev server）。`demo:m0` 只编排后端栈 + 灌入夹具；前端 dev server 由用户在另一终端启动。

**Tech Stack:** Node 20、TypeScript strict（`tsx` 直接运行）、`@aws-sdk/client-s3`、Vitest（仅用于夹具生成器的单元测试）、Docker Compose。

## Global Constraints

- 夹具点云是程序化生成的合成数据，不使用任何真实园区采集数据，天然满足"去标识化"要求。
- 生成器必须是确定性的（无随机数），保证同一份代码每次生成的文件字节完全一致，便于 `git diff` 审查与测试断言精确点数。
- 一键启动脚本必须幂等：重复运行 `pnpm run demo:m0` 不应因资产已存在而报错（依赖 M0-2 `POST /api/v1/gateway/assets` 的幂等登记语义——同 sha256 + 同坐标基准 → 返回同一 asset id）。
- 本计划是 M0 里程碑的最后一块拼图，完成后必须能一次性验证蓝图 10.1 M0 退出条件："点云哈希、坐标基准、轨迹叠加一致；浏览器只读访问受控"。
- `studio-web` 不纳入 docker-compose。`demo:m0` 只编排后端栈 + 灌入夹具；前端 dev server 由用户在另一终端启动。
- 鉴权 token 不写入浏览器持久存储（M0-4 冻结约束，继续生效）。
- TypeScript 严格模式，禁止 `any`（`@typescript-eslint/no-explicit-any: error`）。

---

## 文件结构总览

```text
scripts/
├── package.json
├── tsconfig.json
├── fixtures/
│   ├── generateDemoPointCloud.ts       # 确定性纯函数生成器
│   └── generateDemoPointCloud.test.ts   # Vitest 单测
├── writeDemoFixture.ts                  # 调用生成器写文件到 docs/fixtures/
├── waitForComposeHealth.ts              # 轮询 docker compose ps
└── seedDemoFixture.ts                   # 端到端灌入编排
docs/
├── fixtures/
│   └── demo-park-a/
│       ├── point-cloud.pcd              # 由脚本生成后提交
│       └── trajectory.json              # 同上
└── implementation-status.md             # 追加 M0-5 章节
infra/compose/docker-compose.yml          # 新增 minio-init 服务
package.json                              # 新增 demo:m0 脚本
README.md                                 # 追加一键演示说明
```

---

### Task 1: 确定性夹具生成器

**Files:**
- Create: `scripts/package.json`
- Create: `scripts/tsconfig.json`
- Create: `scripts/fixtures/generateDemoPointCloud.ts`
- Create: `scripts/fixtures/generateDemoPointCloud.test.ts`
- Modify: `pnpm-workspace.yaml`（新增 `scripts` 成员）

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `TrajectoryKeyframe` 类型（`{ sequence: number; position: number[]; headingDeg: number; timestamp: string }`，来自 `packages/contracts/src/generated/schema.d.ts`）
- Produces: `generateDemoPointCloud(): { pcdText: string; trajectory: TrajectoryKeyframe[] }` —— Task 2 的 `writeDemoFixture.ts` 直接调用其输出写文件；Task 4 的 `seedDemoFixture.ts` 间接通过读取 Task 2 生成的固定文件获取数据。

- [ ] **Step 1: 在 `pnpm-workspace.yaml` 新增 `scripts` 成员**

```yaml
packages:
  - "apps/*"
  - "packages/*"
  - "services/*"
  - "scripts"
```

- [ ] **Step 2: 创建 `scripts/package.json`**

```json
{
  "name": "@hdmap/scripts",
  "version": "0.0.0",
  "private": true,
  "type": "module",
  "scripts": {
    "test": "vitest run",
    "write-demo-fixture": "tsx writeDemoFixture.ts",
    "wait-for-compose-health": "tsx waitForComposeHealth.ts",
    "seed-demo-fixture": "tsx seedDemoFixture.ts"
  },
  "dependencies": {
    "@hdmap/contracts": "workspace:*",
    "@aws-sdk/client-s3": "^3.637.0"
  },
  "devDependencies": {
    "typescript": "^5.5.4",
    "tsx": "^4.19.0",
    "vitest": "^4.1.10",
    "@types/node": "^20.16.5"
  }
}
```

- [ ] **Step 3: 创建 `scripts/tsconfig.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "outDir": "dist",
    "rootDir": "."
  },
  "include": ["**/*.ts"],
  "exclude": ["dist", "node_modules"]
}
```

- [ ] **Step 4: 写失败测试(RED)`scripts/fixtures/generateDemoPointCloud.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { generateDemoPointCloud } from "./generateDemoPointCloud.js";

describe("generateDemoPointCloud", () => {
  it("produces a deterministic ASCII PCD ground strip plus two wall clusters", () => {
    const result = generateDemoPointCloud();

    // 地面网格:x 0..40 步进0.5(81 列)× y -1.5..1.5 步进0.5(7 行)= 567
    // 左侧墙体:x [10,12] 步进0.5(5 列)× z [0,2] 步进0.5(5 层)= 25
    // 门岗点簇:x [28,30] 步进0.5(5 列)× z [0,2] 步进0.5(5 层)= 25
    const expectedPointCount = 81 * 7 + 25 + 25;

    const lines = result.pcdText.trim().split("\n");
    const pointsHeaderLine = lines.find((line) => line.startsWith("POINTS"));
    expect(pointsHeaderLine).toBe(`POINTS ${expectedPointCount}`);

    const dataIndex = lines.findIndex((line) => line.startsWith("DATA"));
    const pointLines = lines.slice(dataIndex + 1);
    expect(pointLines).toHaveLength(expectedPointCount);
  });

  it("is fully deterministic across repeated calls (no randomness)", () => {
    const first = generateDemoPointCloud();
    const second = generateDemoPointCloud();
    expect(first.pcdText).toBe(second.pcdText);
    expect(first.trajectory).toEqual(second.trajectory);
  });

  it("produces a trajectory that runs along the ground strip centerline", () => {
    const result = generateDemoPointCloud();
    expect(result.trajectory.length).toBe(21); // 0..40 步进2
    expect(result.trajectory[0]).toMatchObject({ sequence: 0, position: [0, 0, 0.5] });
    expect(result.trajectory.at(-1)).toMatchObject({ sequence: 20, position: [40, 0, 0.5] });
  });
});
```

- [ ] **Step 5: 实现 `generateDemoPointCloud.ts`(GREEN)**

```typescript
import type { TrajectoryKeyframe } from "@hdmap/contracts";

export interface DemoFixture {
  pcdText: string;
  trajectory: TrajectoryKeyframe[];
}

/**
 * 生成一段完全合成、去标识化的"巡逻通道"演示点云:一条沿 X 轴延伸 40 米、
 * 宽 3 米的地面带状点云(轻微正弦起伏模拟地面粗糙度),两组模拟墙体/门岗的
 * 竖直点簇。全程无随机数,保证多次生成字节级一致,便于测试和 git diff 审查。
 */
export function generateDemoPointCloud(): DemoFixture {
  const points: Array<[number, number, number]> = [];

  // 地面带:x [0,40] 步进0.5,y [-1.5,1.5] 步进0.5。
  for (let x = 0; x <= 40; x += 0.5) {
    for (let y = -1.5; y <= 1.5; y += 0.5) {
      const z = Number((0.02 * Math.sin(x / 4)).toFixed(4));
      points.push([roundMeters(x), roundMeters(y), z]);
    }
  }

  // 左侧墙体(模拟建筑边缘):x [10,12],y=3,z [0,2]。
  for (let x = 10; x <= 12; x += 0.5) {
    for (let z = 0; z <= 2; z += 0.5) {
      points.push([roundMeters(x), 3, roundMeters(z)]);
    }
  }

  // 门岗标记点簇:x [28,30],y=-3,z [0,2]。
  for (let x = 28; x <= 30; x += 0.5) {
    for (let z = 0; z <= 2; z += 0.5) {
      points.push([roundMeters(x), -3, roundMeters(z)]);
    }
  }

  const pcdText = buildAsciiPcd(points);

  const trajectory: TrajectoryKeyframe[] = [];
  let sequence = 0;
  for (let x = 0; x <= 40; x += 2) {
    trajectory.push({
      sequence,
      position: [roundMeters(x), 0, 0.5],
      headingDeg: 0,
      timestamp: new Date(Date.UTC(2026, 7, 11, 0, 0, sequence)).toISOString(),
    });
    sequence += 1;
  }

  return { pcdText, trajectory };
}

function roundMeters(value: number): number {
  return Math.round(value * 1000) / 1000;
}

function buildAsciiPcd(points: Array<[number, number, number]>): string {
  const header = [
    "# .PCD v0.7 - Point Cloud Data file format",
    "VERSION 0.7",
    "FIELDS x y z",
    "SIZE 4 4 4",
    "TYPE F F F",
    "COUNT 1 1 1",
    `WIDTH ${points.length}`,
    "HEIGHT 1",
    "VIEWPOINT 0 0 0 1 0 0 0",
    `POINTS ${points.length}`,
    "DATA ascii",
  ].join("\n");

  const body = points.map(([x, y, z]) => `${x} ${y} ${z}`).join("\n");
  return `${header}\n${body}\n`;
}
```

- [ ] **Step 6: 运行测试验证通过**

Run: `pnpm install && pnpm --filter @hdmap/scripts run test`
Expected: PASS（3 个用例）。

- [ ] **Step 7: Commit**

```bash
git add pnpm-workspace.yaml scripts/package.json scripts/tsconfig.json scripts/fixtures/generateDemoPointCloud.ts scripts/fixtures/generateDemoPointCloud.test.ts pnpm-lock.yaml
git commit -m "feat(scripts): 确定性去标识化演示点云/轨迹生成器"
```

---

### Task 2: 生成并提交固定夹具文件

**Files:**
- Create: `scripts/writeDemoFixture.ts`
- Create: `docs/fixtures/demo-park-a/point-cloud.pcd`（由脚本生成，手动运行后提交）
- Create: `docs/fixtures/demo-park-a/trajectory.json`（同上）

**Interfaces:**
- Consumes: Task 1 的 `generateDemoPointCloud`
- Produces: 两个提交进仓库的固定文件，是 Task 4（灌入脚本）读取上传的输入，也是蓝图 9.1 `docs/fixtures/` 目录约定（"去标识化小型测试点云及地图基线"）的落地。

- [ ] **Step 1: 写 `scripts/writeDemoFixture.ts`**

```typescript
import { mkdirSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { generateDemoPointCloud } from "./fixtures/generateDemoPointCloud.js";

const scriptDir = dirname(fileURLToPath(import.meta.url));
const outDir = join(scriptDir, "..", "docs", "fixtures", "demo-park-a");

mkdirSync(outDir, { recursive: true });

const { pcdText, trajectory } = generateDemoPointCloud();

writeFileSync(join(outDir, "point-cloud.pcd"), pcdText, "utf-8");
writeFileSync(join(outDir, "trajectory.json"), JSON.stringify(trajectory, null, 2) + "\n", "utf-8");

console.log(`Wrote fixture files to ${outDir}`);
```

- [ ] **Step 2: 运行脚本生成夹具文件**

Run: `pnpm --filter @hdmap/scripts run write-demo-fixture`
Expected: 打印 `Wrote fixture files to .../docs/fixtures/demo-park-a`，且 `docs/fixtures/demo-park-a/point-cloud.pcd`、`trajectory.json` 两个文件被创建。

- [ ] **Step 3: 验证生成文件能被 asset-worker 的解析器正确解析（交叉验证两个计划的契约一致）**

先确保 asset-worker 有 dist 产物：
```bash
pnpm --filter @hdmap/asset-worker run build
```

然后验证解析：
```bash
node -e "
const { parseAsciiPcd } = await import('./services/asset-worker/dist/pcdParser.js');
const { readFileSync } = await import('node:fs');
const buf = readFileSync('docs/fixtures/demo-park-a/point-cloud.pcd');
const points = parseAsciiPcd(buf);
console.log('parsed point count:', points.length / 3);
"
```
Expected: 输出 `parsed point count: 617`（与 Task 1 测试中断言的 `81*7+25+25=617` 一致）。

- [ ] **Step 4: Commit**

```bash
git add scripts/writeDemoFixture.ts docs/fixtures/demo-park-a/point-cloud.pcd docs/fixtures/demo-park-a/trajectory.json
git commit -m "feat(fixtures): 生成并提交去标识化演示点云/轨迹夹具"
```

---

### Task 3: Compose 健康检查等待脚本

**Files:**
- Create: `scripts/waitForComposeHealth.ts`

**Interfaces:**
- Consumes: 无（直接 shell 出 `docker compose ps`）
- Produces: `waitForComposeHealth(serviceNames: string[], timeoutMs: number): Promise<void>` —— Task 4 的 `seedDemoFixture.ts` 和 Task 6 的 `demo:m0` 脚本用它确认 `postgres`/`minio`/`studio-api`/`asset-worker` 全部 healthy 后再继续灌入夹具，避免竞态。

- [ ] **Step 1: 写 `scripts/waitForComposeHealth.ts`**

```typescript
import { execFileSync } from "node:child_process";

interface ComposePsEntry {
  Service: string;
  Health: string;
}

/**
 * 轮询 `docker compose ps`，等待指定服务全部达到 healthy 状态。
 * 超时后抛出错误。每 2 秒检查一次。
 */
export async function waitForComposeHealth(
  serviceNames: string[],
  timeoutMs: number,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;

  while (Date.now() < deadline) {
    const raw = execFileSync(
      "docker",
      ["compose", "-f", "infra/compose/docker-compose.yml", "ps", "--format", "json"],
      { encoding: "utf-8" },
    );

    const entries: ComposePsEntry[] = raw
      .trim()
      .split("\n")
      .filter((line) => line.length > 0)
      .map((line) => JSON.parse(line) as ComposePsEntry);

    const allHealthy = serviceNames.every((name) => {
      const entry = entries.find((e) => e.Service === name);
      return entry?.Health === "healthy";
    });

    if (allHealthy) {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 2000));
  }

  throw new Error(
    `Timed out after ${timeoutMs}ms waiting for services to become healthy: ${serviceNames.join(", ")}`,
  );
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const services = process.argv.slice(2);
  waitForComposeHealth(
    services.length > 0 ? services : ["postgres", "minio", "studio-api", "asset-worker"],
    120_000,
  )
    .then(() => console.log("All services healthy."))
    .catch((error: unknown) => {
      console.error(error);
      process.exit(1);
    });
}
```

- [ ] **Step 2: 验证脚本在栈未启动时会超时报错（RED 场景的合理性检查）**

Run: `docker compose -f infra/compose/docker-compose.yml down -v 2>/dev/null; timeout 15 pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres || echo "expected timeout"`
Expected: 打印 `expected timeout`（脚本在没有容器运行时应持续重试直至超时，而不是立即崩溃或误报健康）。

- [ ] **Step 3: 验证脚本在栈已启动时能正确探测 healthy**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d postgres minio
pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio
```
Expected: 打印 `All services healthy.`，退出码 0。

- [ ] **Step 4: 清理**

Run: `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 5: Commit**

```bash
git add scripts/waitForComposeHealth.ts
git commit -m "feat(scripts): docker compose 健康检查等待工具"
```

---

### Task 4: 端到端夹具灌入编排脚本

**Files:**
- Create: `scripts/seedDemoFixture.ts`

**Interfaces:**
- Consumes: M0-2 的 `/api/v1/dev/tokens`、`/api/v1/map-projects`、`/api/v1/map-projects/{id}/sessions`、`/api/v1/gateway/assets`；M0-3 的 `/internal/process-asset`；Task 2 生成的固定夹具文件。
- Produces: 在标准输出打印 `PROJECT_ID=<uuid>`、`SESSION_ID=<uuid>`、`ASSET_ID=<uuid>` 和 `VIEWER_URL=http://localhost:5173/session/<sessionId>?token=<token>`，供 Task 6 的一键启动脚本和用户使用。

- [ ] **Step 1: 写 `scripts/seedDemoFixture.ts`**

```typescript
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
  await s3.send(
    new PutObjectCommand({ Bucket: MINIO_BUCKET, Key: rawKey, Body: pcdBuffer }),
  );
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
```

- [ ] **Step 2: 端到端手动验证（需要完整栈已启动）**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio studio-api asset-worker
pnpm --filter @hdmap/scripts run seed-demo-fixture
```
Expected: 最后打印四行 `PROJECT_ID=...`、`SESSION_ID=...`、`ASSET_ID=...`、`VIEWER_URL=http://localhost:5173/session/...?token=...`，退出码 0。

- [ ] **Step 3: 验证 manifest 可读且坐标/哈希链一致**

Run（把上一步输出的 `SESSION_ID` 代入，用 `VIEWER_URL` 中的 token 或重新签发一个 MAP_EDITOR token）：
```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/dev/tokens \
  -H 'Content-Type: application/json' \
  -d '{"subject":"verify-script","roles":["MAP_EDITOR"]}' | node -pe "JSON.parse(require('fs').readFileSync(0,'utf-8')).token")
curl -sf -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8080/api/v1/map-sessions/<SESSION_ID>/point-cloud/manifest" | node -pe "
    const m = JSON.parse(require('fs').readFileSync(0,'utf-8'));
    JSON.stringify({ srid: m.srid, chunkCount: m.chunks.length, trajectoryCount: m.trajectory.length })
  "
```
Expected: 输出类似 `{"srid":4547,"chunkCount":<N>,"trajectoryCount":21}`，`srid` 与登记时一致，`trajectoryCount` 精确等于 21（对应 Task 1 生成器的确定性轨迹点数）。

- [ ] **Step 4: 重复运行验证幂等性**

Run: `pnpm --filter @hdmap/scripts run seed-demo-fixture`（第二次运行）
Expected: 不报错，`ASSET_ID` 与第一次运行完全相同（幂等登记生效），`SESSION_ID`/`PROJECT_ID` 会是新的（因为项目/会话创建端点本身不做幂等，这是预期行为——每次运行会创建一个新会话并绑定同一个已存在的点云资产）。

- [ ] **Step 5: 清理**

Run: `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 6: Commit**

```bash
git add scripts/seedDemoFixture.ts
git commit -m "feat(scripts): 端到端夹具灌入编排脚本(建桶/登记资产/触发处理)"
```

---

### Task 5: MinIO bucket 引导

**Files:**
- Modify: `infra/compose/docker-compose.yml`（新增 `minio-init` 一次性服务）

**Interfaces:**
- Consumes: `infra/compose/.env` 中的 `MINIO_ROOT_USER`/`MINIO_ROOT_PASSWORD`/`MINIO_BUCKET`
- Produces: 整栈从零启动时，`minio-init` 服务自动创建 `MINIO_BUCKET` bucket。`studio-api`、`asset-worker`、`seedDemoFixture.ts` 的 `ensureBucket()` 不再因 bucket 不存在而失败。

- [ ] **Step 1: 在 `infra/compose/docker-compose.yml` 的 `asset-worker` 服务之后、`volumes:` 之前新增 `minio-init` 服务**

```yaml
  minio-init:
    image: minio/mc:RELEASE.2024-08-29T01-40-52Z
    depends_on:
      minio:
        condition: service_healthy
    entrypoint: >
      /bin/sh -c "
      mc alias set local http://minio:9000 ${MINIO_ROOT_USER} ${MINIO_ROOT_PASSWORD} &&
      mc mb --ignore-existing local/${MINIO_BUCKET} &&
      echo 'Bucket ${MINIO_BUCKET} ready.'
      "
    restart: "no"
```

- [ ] **Step 2: 验证整栈从零启动时 bucket 自动创建**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
docker compose -f infra/compose/docker-compose.yml logs minio-init
```
Expected: `minio-init` 日志打印 `Bucket hdmap-point-cloud ready.`，退出码 0，`restart: "no"` 保证不重启。

- [ ] **Step 3: 验证 `studio-api` 和 `asset-worker` 在 `minio-init` 之后启动**

确认 `studio-api` 的 `depends_on` 不需要加 `minio-init`（`studio-api` 不直接写 MinIO bucket，只做预签名；`asset-worker` 通过 `ensureBucket` 双保险）。如果 `asset-worker` 启动时 `minio-init` 还没跑完，`ensureBucket` 会兜底创建。

- [ ] **Step 4: 清理**

Run: `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 5: Commit**

```bash
git add infra/compose/docker-compose.yml
git commit -m "feat(compose): minio-init 一次性服务自动引导 bucket"
```

---

### Task 6: 根 `demo:m0` 一键脚本 + M0-4 e2e 全栈验证

**Files:**
- Modify: `package.json`（根，新增 `demo:m0` 脚本）

**Interfaces:**
- Consumes: Task 3-4 的脚本、Task 5 的 compose 编排、M0-4 的 Playwright e2e
- Produces: `pnpm run demo:m0` —— 唯一的一键演示入口，是 M0 里程碑验收时应实际执行的命令。

- [ ] **Step 1: 在根 `package.json` 的 `scripts` 中新增 `demo:m0`**

```json
    "demo:m0": "docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build && pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio studio-api asset-worker && pnpm --filter @hdmap/scripts run seed-demo-fixture"
```

- [ ] **Step 2: 端到端验证一条命令跑通全链路**

前置：确保 `infra/compose/.env` 已存在（`cp infra/compose/.env.example infra/compose/.env`，若已存在则跳过）。

Run: `pnpm run demo:m0`
Expected: 命令执行到底，最终打印四行 `PROJECT_ID=...`、`SESSION_ID=...`、`ASSET_ID=...`、`VIEWER_URL=http://localhost:5173/session/...?token=...`，退出码 0。整个过程涵盖：构建并启动全部后端容器 → 等待健康检查 → 建桶/上传夹具/创建项目会话/登记资产/触发分块处理。

- [ ] **Step 3: 启动前端 dev server 并用 VIEWER_URL 验证浏览器渲染**

在另一终端运行：
```bash
pnpm --filter studio-web run dev
```

然后用 `demo:m0` 输出的 `VIEWER_URL` 在浏览器中打开，验证：
- 会话顶部栏显示正确的 sessionId
- `<canvas>` 元素可见（Three.js 场景挂载）
- 状态栏显示"区块加载:4/4"（或对应 chunk 数）
- 轨迹线渲染
- 无 token 或错误角色 token 被阻断

- [ ] **Step 4: 对全栈运行 M0-4 e2e**

确保后端栈正在运行（`demo:m0` 已启动），前端 dev server 正在运行（Step 3）。

Run:
```bash
# 生成截图基线（首次运行或截图更新时）
pnpm --filter studio-web run e2e -- --update-snapshots

# 正式运行（无 --update-snapshots）
pnpm --filter studio-web run e2e
```
Expected: 4 个用例全部 PASS：
- `potree-spike`（无需后端，验证内存八叉树构建）
- `session-viewer > renders point cloud and trajectory for an authorized viewer`（需全栈）
- `session-viewer > blocks access for a token without a viewer role`（需全栈）
- `session-viewer > blocks access when the URL has no token`（需全栈）

- [ ] **Step 5: 验证 M0 退出条件**

确认以下 M0 退出条件（蓝图 10.1）均已满足：

1. **点云哈希、坐标基准、轨迹叠加一致**：
   - `seedDemoFixture.ts` 计算 PCD 的 sha256 并传给 asset-worker，asset-worker 重新计算并校验（M0-3 已实现）
   - manifest 返回的 `srid=4547` 与登记时一致（Task 4 Step 3 已验证）
   - manifest 返回的 `trajectoryCount=21` 与生成器一致（Task 4 Step 3 已验证）
2. **浏览器只读访问受控**：
   - 无 token → 错误态（e2e `blocks access when the URL has no token` PASS）
   - 错误角色 → 错误态（e2e `blocks access for a token without a viewer role` PASS）
   - `SecurityBaselineTest` 无令牌 401（M0-2 已覆盖）

- [ ] **Step 6: 清理**

Run: `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 7: Commit**

```bash
git add package.json
git commit -m "feat: 新增 demo:m0 一键启动脚本,打通端到端夹具演示"
```

---

### Task 7: 文档收尾

**Files:**
- Modify: `docs/implementation-status.md`（追加 M0-5 章节 + M0 退出条件核对 + 更新里程碑总览）
- Modify: `README.md`（新增一键演示小节）

**Interfaces:**
- Consumes: 全部 M0 子计划的完成状态（M0-1 至 M0-5）
- Produces: M0 里程碑的最终验收文档。

- [ ] **Step 1: 更新 `docs/implementation-status.md` 里程碑总览表**

将 M0-5 行从：
```
| M0-5 | 端到端夹具、演示、文档收尾 | ⏳ 待开始 |
```
改为：
```
| M0-5 | 端到端夹具、演示、文档收尾 | ✅ 完成(demo:m0 一键打通,e2e 4/4 PASS,M0 退出条件已验证) |
```

- [ ] **Step 2: 在 `docs/implementation-status.md` 的 M0-4 章节之后、"## 启动方式"之前新增 M0-5 章节**

```markdown
## M0-5:端到端夹具、一键演示与文档收尾

**提交范围**: `<first>..<last>`(<N> 次提交,<M> 个文件,<X> 次插入)
**分支**: `worktree-m0-5-impl`(已合并至 `master`,worktree 已清理)
**最终全分支审查**: <APPROVE / 建议修复后合并>

### 产出物

- **确定性夹具生成器**(`<hash>`):`scripts/` pnpm workspace 包(`@hdmap/scripts`);`generateDemoPointCloud()` 纯函数生成 617 点 ASCII PCD(81×7 地面带 + 25+25 两面墙点簇,无随机数)+ 21 帧轨迹;Vitest 3 用例验证点数、确定性、轨迹形状。
- **固定夹具文件**(`<hash>`):`docs/fixtures/demo-park-a/point-cloud.pcd` + `trajectory.json`(蓝图 9.1 `docs/fixtures/` 目录约定落地);交叉验证 asset-worker `parseAsciiPcd` 能正确解析。
- **Compose 健康检查工具**(`<hash>`):`waitForComposeHealth.ts` 轮询 `docker compose ps` 等待 4 个后端服务 healthy,超时 120 秒。
- **端到端夹具灌入脚本**(`<hash>`):`seedDemoFixture.ts` 建桶(幂等)→上传 PCD/轨迹→签发 token→建项目/会话→登记资产(幂等)→触发 asset-worker→输出 `PROJECT_ID`/`SESSION_ID`/`ASSET_ID`/`VIEWER_URL`。
- **MinIO bucket 引导**(`<hash>`):`docker-compose.yml` 新增 `minio-init` 一次性服务(`mc mb --ignore-existing`),整栈从零启动时自动创建 bucket。
- **根 `demo:m0` 一键脚本**(`<hash>`):`docker compose up -d --build` → `waitForComposeHealth` → `seedDemoFixture`;输出 `VIEWER_URL` 供浏览器打开。
- **M0-4 e2e 全栈验证**(`<hash>`):Playwright 4 用例 PASS(`potree-spike` + `session-viewer` 3 个);截图基线已生成;M0 退出条件已验证。

### 测试结果

- `pnpm --filter @hdmap/scripts run test` → 3 tests, 0 failures(夹具生成器)
- `pnpm --filter studio-web run e2e` → 4 tests PASS(对全栈运行:`potree-spike` + `session-viewer` 3 个)
- `pnpm run demo:m0` → 退出码 0,输出 `SESSION_ID=<uuid>` + `VIEWER_URL=...`

### M0 退出条件核对(蓝图 10.1)

- [x] 点云哈希、坐标基准、轨迹叠加一致——`seedDemoFixture.ts` 全流程验证(sha256 校验 + manifest srid=4547 + trajectoryCount=21)
- [x] 浏览器只读访问受控——无令牌返回 401(`SecurityBaselineTest`),错误角色被阻断(e2e `blocks access for a token without a viewer role` PASS),无 token URL 被阻断(e2e `blocks access when the URL has no token` PASS)

### Deferred 项(留到 M1,不阻塞 M0 完成)

**M0-3.x 清理(小改动,不涉及新接口)**

1. `asset-worker → studio-api` 调用未透传 `X-Trace-Id`
2. `services/asset-worker/Dockerfile` 未拷贝 `pnpm-lock.yaml` + 缺 `.dockerignore`
3. `ManifestController` 直连 Repository,未复用 Service 层
4. 各 Task 1-7 评审 Minor 项

**M0-5 deferred(需新接口或跨服务测试)**

5. asset-worker 权威校验(缺 `GET /gateway/assets/{assetId}` 端点)
6. 跨服务 seam test(manifest.json TS↔Java 序列化一致性)

### 交接契约(M1 固定接口)

- `pnpm run demo:m0` 打印的 `SESSION_ID=<uuid>` 格式(独占一行)是后续自动化脚本解析会话 ID 的稳定契约
- `docs/fixtures/demo-park-a/` 是蓝图的"去标识化小型测试点云及地图基线"落地
- M1 编辑功能需扩展 `packages/contracts/openapi/studio-api.yaml`(`MapRevision`/`SemanticFeature`/`FeatureRelation` schema)和 `infra/db` 迁移——遵循先扩展 contracts、再实现后端、再接前端的模式
- `studio-web` 不在 docker-compose 中,由 Playwright `webServer` 或用户手动启动 dev server
```

（注意：实际提交时需用真实的提交哈希、文件数、插入行数替换 `<hash>`/`<N>`/`<M>`/`<X>`/`<first>`/`<last>` 等占位符。审查结果和分支名根据实际情况填写。）

- [ ] **Step 3: 更新 `README.md`——在 M0-4 章节之后追加 M0-5 一键演示小节**

在 README.md 的 M0-4 小节末尾（`> 端到端夹具与全栈真实链路验证将随 M0-5 计划接入...` 那行之后）追加：

```markdown
### M0-5:一键演示与文档收尾

新增 `scripts/` pnpm workspace 包(`@hdmap/scripts`),含确定性夹具生成器、compose 健康检查工具和端到端灌入编排脚本。根 `pnpm run demo:m0` 一键启动整条 M0 链路:

```bash
# 1. 准备环境变量(首次)
cp infra/compose/.env.example infra/compose/.env

# 2. 一键启动整栈 + 灌入夹具
pnpm run demo:m0
# 输出示例:
#   PROJECT_ID=<uuid>
#   SESSION_ID=<uuid>
#   ASSET_ID=<uuid>
#   VIEWER_URL=http://localhost:5173/session/<sessionId>?token=<token>

# 3. 在另一终端启动前端 dev server
pnpm --filter studio-web run dev

# 4. 用 VIEWER_URL 在浏览器中打开,查看只读 3D 点云与轨迹
```

`demo:m0` 做了什么:构建并启动 PostGIS + MinIO + studio-api + asset-worker + minio-init 五个容器 → 等待健康检查 → 建桶/上传夹具/创建项目会话/登记资产/触发分块处理。`minio-init` 是一次性服务,自动创建 MinIO bucket,保证整栈从零启动时不会因 bucket 不存在而失败。

夹具文件位于 `docs/fixtures/demo-park-a/`(程序化生成的去标识化合成数据,617 点 + 21 帧轨迹),是蓝图 9.1 `docs/fixtures/` 目录约定的"去标识化小型测试点云及地图基线"落地。
```

- [ ] **Step 4: Commit**

```bash
git add docs/implementation-status.md README.md
git commit -m "docs: M0-5 完成后更新实现状态与启动方式,核对 M0 退出条件"
```

---

## M0 完成后交给 M1 计划的契约

- `docs/implementation-status.md` 中的 M0 表格是 M1 计划编写时必须先核对的现状基线。
- `pnpm run demo:m0` 打印的 `SESSION_ID=<uuid>` 格式（独占一行）是任何后续自动化脚本（CI、其他里程碑的端到端测试）解析会话 ID 的稳定契约，不应更改输出格式而不同步更新消费方。
- `docs/fixtures/demo-park-a/` 是蓝图的"去标识化小型测试点云及地图基线"落地，M1+ 可复用。
- M1 编辑功能（编辑锁、操作协议、通道/区域/任务点工具）将需要在 `packages/contracts/openapi/studio-api.yaml` 中新增 `MapRevision`/`SemanticFeature`/`FeatureRelation` 等 schema，并在 `infra/db` 迁移中新增对应表——遵循与本系列计划相同的模式：先扩展 contracts，再实现后端，再接前端。
