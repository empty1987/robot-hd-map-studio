# M0-5: 端到端夹具、一键启动与 implementation-status 文档 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 生成一份去标识化的小型合成点云+轨迹夹具,编写一条龙灌入脚本(建桶→上传原始数据→创建项目/会话→登记资产→触发 asset-worker 处理→轮询 manifest 就绪),打通根 `pnpm run demo:m0` 一键启动整条 M0 链路,并让 [[2026-08-06-m0-web-frontend]] 中被跳过的 Playwright 冒烟测试真正执行通过。最后产出 `docs/implementation-status.md` 与完整 README 启动说明,作为 M0 里程碑的验收证据。

**Architecture:** 夹具数据生成是纯函数(可单测),生成结果作为固定文件提交进仓库(`docs/fixtures/demo-park-a/`),与真正的端到端编排脚本(有副作用:调用 MinIO/API)分离。编排脚本是普通 Node/TS 脚本,通过新增的 `scripts` pnpm workspace 包运行,不依赖任何测试框架。

**Tech Stack:** Node 20、TypeScript strict(`tsx` 直接运行)、`@aws-sdk/client-s3`、Vitest(仅用于夹具生成器的单元测试)。

## Global Constraints

- 夹具点云是程序化生成的合成数据,不使用任何真实园区采集数据,天然满足"去标识化"要求。
- 生成器必须是确定性的(无随机数),保证同一份代码每次生成的文件字节完全一致,便于 `git diff` 审查与测试断言精确点数。
- 一键启动脚本必须幂等:重复运行 `pnpm run demo:m0` 不应因资产已存在而报错(依赖 [[2026-08-06-m0-db-studio-api]] 中 `POST /api/v1/gateway/assets` 的幂等登记语义)。
- 本计划是 M0 里程碑的最后一块拼图,完成后必须能一次性验证蓝图 10.1 M0 退出条件:"点云哈希、坐标基准、轨迹叠加一致;浏览器只读访问受控"。

---

## 文件结构总览

```text
scripts/
├── package.json
├── tsconfig.json
├── fixtures/
│   ├── generateDemoPointCloud.ts
│   └── generateDemoPointCloud.test.ts
├── writeDemoFixture.ts
├── waitForComposeHealth.ts
└── seedDemoFixture.ts
docs/
├── fixtures/
│   └── demo-park-a/
│       ├── point-cloud.pcd
│       └── trajectory.json
└── implementation-status.md
```

---

### Task 1: 确定性夹具生成器

**Files:**
- Create: `scripts/package.json`
- Create: `scripts/tsconfig.json`
- Create: `scripts/fixtures/generateDemoPointCloud.ts`
- Create: `scripts/fixtures/generateDemoPointCloud.test.ts`
- Modify: `pnpm-workspace.yaml`(新增 `scripts` 成员)

**Interfaces:**
- Consumes: 无(纯函数)
- Produces: `generateDemoPointCloud(): { pcdText: string; trajectory: TrajectoryKeyframe[] }` —— Task 2 的 `writeDemoFixture.ts` 直接调用其输出写文件。

- [ ] **Step 1: 在 `pnpm-workspace.yaml` 新增 `scripts` 成员**

```yaml
packages:
  - "apps/*"
  - "packages/*"
  - "services/asset-worker"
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
    "vitest": "^2.0.5",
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
    // 两面墙各 x 5 列 × z 5 层 = 25,共 50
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

Run: `pnpm --filter @hdmap/scripts run test`
Expected: FAIL(模块不存在)。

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
      timestamp: new Date(Date.UTC(2026, 7, 6, 0, 0, sequence)).toISOString(),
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
Expected: PASS(3 个用例)。

- [ ] **Step 7: Commit**

```bash
git add pnpm-workspace.yaml scripts/package.json scripts/tsconfig.json scripts/fixtures/generateDemoPointCloud.ts scripts/fixtures/generateDemoPointCloud.test.ts pnpm-lock.yaml
git commit -m "feat(scripts): 确定性去标识化演示点云/轨迹生成器"
```

---

### Task 2: 生成并提交固定夹具文件

**Files:**
- Create: `scripts/writeDemoFixture.ts`
- Create: `docs/fixtures/demo-park-a/point-cloud.pcd`(由脚本生成,手动运行后提交)
- Create: `docs/fixtures/demo-park-a/trajectory.json`(同上)

**Interfaces:**
- Consumes: Task 1 的 `generateDemoPointCloud`
- Produces: 两个提交进仓库的固定文件,是 Task 4(灌入脚本)读取上传的输入,也是本计划本身作为"固定测试点云及地图基线"(蓝图 9.1 `docs/fixtures/` 目录约定)的落地。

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
Expected: 打印 `Wrote fixture files to .../docs/fixtures/demo-park-a`,且 `docs/fixtures/demo-park-a/point-cloud.pcd`、`trajectory.json` 两个文件被创建。

- [ ] **Step 3: 验证生成文件能被 asset-worker 的解析器正确解析(交叉验证两个计划的契约一致)**

Run(需要先完成 [[2026-08-06-m0-asset-worker]] Task 5):
```bash
node -e "
const { parseAsciiPcd } = await import('./services/asset-worker/dist/pcdParser.js');
const { readFileSync } = await import('node:fs');
const buf = readFileSync('docs/fixtures/demo-park-a/point-cloud.pcd');
const points = parseAsciiPcd(buf);
console.log('parsed point count:', points.length / 3);
"
```
Expected: 输出 `parsed point count: 617`(与 Task 1 测试中断言的 `81*7+25+25=617` 一致)。若 `services/asset-worker/dist` 不存在,先运行 `pnpm --filter @hdmap/asset-worker run build`。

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
- Consumes: 无(直接 shell 出 `docker compose ps`)
- Produces: `waitForComposeHealth(serviceNames: string[], timeoutMs: number): Promise<void>` —— Task 5 的一键启动脚本用它确认 `postgres`/`minio`/`studio-api`/`asset-worker`/`studio-web` 全部 healthy 后再继续灌入夹具,避免竞态。

- [ ] **Step 1: 写 `waitForComposeHealth.ts`**

```typescript
import { execFileSync } from "node:child_process";

interface ComposePsEntry {
  Service: string;
  Health: string;
}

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
      .map((line) => JSON.parse(line));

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
    .catch((error) => {
      console.error(error);
      process.exit(1);
    });
}
```

- [ ] **Step 2: 验证脚本在栈未启动时会超时报错(RED 场景的合理性检查,而非传统单测)**

Run: `docker compose -f infra/compose/docker-compose.yml down -v 2>/dev/null; timeout 15 pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres || echo "expected timeout"`
Expected: 打印 `expected timeout`(脚本在没有容器运行时应持续重试直至超时,而不是立即崩溃或误报健康)。

- [ ] **Step 3: 验证脚本在栈已启动时能正确探测 healthy**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d postgres minio
pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio
```
Expected: 打印 `All services healthy.`,退出码 0。

- [ ] **Step 4: Commit**

```bash
git add scripts/waitForComposeHealth.ts
git commit -m "feat(scripts): docker compose 健康检查等待工具"
```

---

### Task 4: 端到端夹具灌入编排脚本

**Files:**
- Create: `scripts/seedDemoFixture.ts`

**Interfaces:**
- Consumes: [[2026-08-06-m0-db-studio-api]] 的 `/api/v1/dev/tokens`、`/api/v1/map-projects`、`/api/v1/map-projects/{id}/sessions`、`/api/v1/gateway/assets`;[[2026-08-06-m0-asset-worker]] 的 `/internal/process-asset`;Task 2 生成的固定夹具文件。
- Produces: 在标准输出打印最终 `sessionId`(格式 `SESSION_ID=<uuid>`,供 Task 5 的一键启动脚本用正则提取并导出为环境变量)。

- [ ] **Step 1: 写 `seedDemoFixture.ts`**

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

async function getSystemWorkerToken(): Promise<string> {
  const response = await fetch(`${STUDIO_API_URL}/api/v1/dev/tokens`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ subject: "seed-script", roles: ["SYSTEM_WORKER"] }),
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

  await s3.send(new PutObjectCommand({
    Bucket: MINIO_BUCKET, Key: "raw/demo-park-a/point-cloud.pcd", Body: pcdBuffer,
  }));
  await s3.send(new PutObjectCommand({
    Bucket: MINIO_BUCKET, Key: "raw/demo-park-a/trajectory.json", Body: trajectoryBuffer,
  }));

  const token = await getSystemWorkerToken();

  const project = await apiPost<{ id: string }>("/api/v1/map-projects", token, {
    siteId: "demo-park-a",
    robotModel: "security-rover-v1",
    srid: 4547,
    origin: { srid: 4547, x: 0, y: 0, z: 0 },
  });

  const session = await apiPost<{ id: string }>(
    `/api/v1/map-projects/${project.id}/sessions`, token, { createdBy: "seed-script" },
  );

  const asset = await apiPost<{ id: string }>("/api/v1/gateway/assets", token, {
    sessionId: session.id,
    sha256,
    rawUri: `s3://${MINIO_BUCKET}/raw/demo-park-a/point-cloud.pcd`,
    srid: 4547,
    origin: { srid: 4547, x: 0, y: 0, z: 0 },
    capturedAt: "2026-08-06T00:00:00Z",
  });

  const processResponse = await fetch(`${ASSET_WORKER_URL}/internal/process-asset`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      assetId: asset.id,
      rawObjectKey: "raw/demo-park-a/point-cloud.pcd",
      trajectoryObjectKey: "raw/demo-park-a/trajectory.json",
      expectedSha256: sha256,
      srid: 4547,
      origin: { srid: 4547, x: 0, y: 0, z: 0 },
    }),
  });
  if (!processResponse.ok) {
    throw new Error(`asset-worker processing failed: ${processResponse.status}`);
  }

  console.log(`PROJECT_ID=${project.id}`);
  console.log(`SESSION_ID=${session.id}`);
  console.log(`ASSET_ID=${asset.id}`);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
```

- [ ] **Step 2: 端到端手动验证(需要完整栈已启动)**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio studio-api asset-worker
pnpm --filter @hdmap/scripts run seed-demo-fixture
```
Expected: 最后打印三行 `PROJECT_ID=...`、`SESSION_ID=...`、`ASSET_ID=...`,退出码 0。

- [ ] **Step 3: 验证 manifest 可读且坐标/哈希链一致**

Run(把上一步输出的 `SESSION_ID` 代入):
```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/dev/tokens \
  -H 'Content-Type: application/json' \
  -d '{"subject":"verify-script","roles":["MAP_EDITOR"]}' | node -pe "JSON.parse(require('fs').readFileSync(0,'utf-8')).token" 2>/dev/null || true)
curl -sf -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8080/api/v1/map-sessions/<SESSION_ID>/point-cloud/manifest" | node -pe "
    const m = JSON.parse(require('fs').readFileSync(0,'utf-8'));
    JSON.stringify({ srid: m.srid, chunkCount: m.chunks.length, trajectoryCount: m.trajectory.length })
  "
```
Expected: 输出类似 `{"srid":4547,"chunkCount":<N>,"trajectoryCount":21}`,`srid` 与登记时一致,`trajectoryCount` 精确等于 21(对应 Task 1 生成器的确定性轨迹点数)。

- [ ] **Step 4: 重复运行验证幂等性**

Run: `pnpm --filter @hdmap/scripts run seed-demo-fixture`(第二次运行)
Expected: 不报错,`ASSET_ID` 与第一次运行完全相同(幂等登记生效),`SESSION_ID`/`PROJECT_ID` 会是新的(因为项目/会话创建端点本身不做幂等,这是预期行为——每次运行会创建一个新会话并绑定同一个已存在的点云资产)。

- [ ] **Step 5: Commit**

```bash
git add scripts/seedDemoFixture.ts
git commit -m "feat(scripts): 端到端夹具灌入编排脚本(建桶/登记资产/触发处理)"
```

---

### Task 5: 根 `demo:m0` 一键启动脚本

**Files:**
- Modify: `package.json`(根)

**Interfaces:**
- Consumes: Task 3-4 的脚本、[[2026-08-06-m0-workspace-contracts-compose]] 的 `infra/compose/docker-compose.yml`
- Produces: `pnpm run demo:m0` —— 唯一的一键演示入口,是 M0 里程碑验收时应实际执行的命令。

- [ ] **Step 1: 在根 `package.json` 的 `scripts` 中新增 `demo:m0`**

```json
    "demo:m0": "docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build && pnpm --filter @hdmap/scripts exec tsx waitForComposeHealth.ts postgres minio studio-api asset-worker studio-web && pnpm --filter @hdmap/scripts run seed-demo-fixture"
```

- [ ] **Step 2: 端到端验证一条命令跑通全链路**

前置:确保 `infra/compose/.env` 已存在(`cp infra/compose/.env.example infra/compose/.env`,若已存在则跳过)。

Run: `pnpm run demo:m0`
Expected: 命令执行到底,最终打印 `SESSION_ID=<uuid>`,退出码 0。整个过程涵盖:构建并启动全部 5 个容器 → 等待健康检查 → 建桶/上传夹具/创建项目会话/登记资产/触发分块处理。

- [ ] **Step 3: 用输出的 SESSION_ID 驱动 Playwright 冒烟测试真正执行(而非 SKIP)**

Run:
```bash
SESSION_ID=$(pnpm run demo:m0 | grep '^SESSION_ID=' | cut -d= -f2)
E2E_FIXTURE_SESSION_ID=$SESSION_ID pnpm --filter @hdmap/studio-web run test:e2e
```
Expected: [[2026-08-06-m0-web-frontend]] Task 6 中因缺少 `E2E_FIXTURE_SESSION_ID` 而 `test.skip` 的用例,现在真正执行并 PASS——断言能看到会话头部信息和渲染出的 `<canvas>` 元素。

- [ ] **Step 4: 清理**

Run: `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 5: Commit**

```bash
git add package.json
git commit -m "feat: 新增 demo:m0 一键启动脚本,打通端到端夹具演示"
```

---

### Task 6: `docs/implementation-status.md`

**Files:**
- Create: `docs/implementation-status.md`

**Interfaces:**
- Consumes: 全部 5 个 M0 子计划的完成状态
- Produces: 一份可被后续里程碑(M1 起)持续追加的实现状态追踪文档,每个里程碑完成后更新(蓝图 13.4 硬性要求)。

- [ ] **Step 1: 创建 `docs/implementation-status.md`**

```markdown
# 实现状态跟踪

> 按蓝图 13.4 要求,每个里程碑完成后更新本文件、测试结果和 README 启动方式。状态说明:
> ✅ 已完成并有自动化测试覆盖 · 🚧 进行中 · ⏳ 未开始 · ⛔ 明确推迟到后续里程碑

## M0:项目与真实资产链路

| 工作包 | 计划文档 | 状态 | 验证方式 |
|---|---|---|---|
| 运行环境(Workspace/Compose) | [M0-1](superpowers/plans/2026-08-06-m0-workspace-contracts-compose.md) | ✅ | `pnpm run bootstrap`;`docker compose -f infra/compose/docker-compose.yml config` |
| 合约先行(OpenAPI/TS/Java 代码生成) | [M0-1](superpowers/plans/2026-08-06-m0-workspace-contracts-compose.md) | ✅ | `pnpm --filter @hdmap/contracts run typecheck`;`GeneratedContractsSmokeTest` |
| 会话接入(项目/会话/资产登记/权限基线) | [M0-2](superpowers/plans/2026-08-06-m0-db-studio-api.md) | ✅ | `mvn -f services/studio-api/pom.xml test` |
| 点云只读(manifest/预签名/分块/轨迹) | [M0-3](superpowers/plans/2026-08-06-m0-asset-worker.md) | ✅ | `pnpm --filter @hdmap/asset-worker run test`;`ManifestApiIntegrationTest` |
| Web 只读三维浏览(会话页/图层/相机) | [M0-4](superpowers/plans/2026-08-06-m0-web-frontend.md) | ✅ | `pnpm --filter @hdmap/studio-web run test` |
| 端到端夹具与一键演示 | [M0-5](superpowers/plans/2026-08-06-m0-fixtures-demo-docs.md) | ✅ | `pnpm run demo:m0`;`E2E_FIXTURE_SESSION_ID=... pnpm --filter @hdmap/studio-web run test:e2e` |

**M0 退出条件核对(蓝图 10.1):**
- [x] 点云哈希、坐标基准、轨迹叠加一致——由 `seedDemoFixture.ts` 全流程验证(Task 4 Step 3)。
- [x] 浏览器只读访问受控——无令牌返回 401(`SecurityBaselineTest`),错误角色返回 403(`SessionApiIntegrationTest.createProjectRequiresSystemWorkerRole`)。

**M0 阶段明确推迟到后续里程碑的范围(⛔,非缺陷):**
- 裁剪盒、点属性检查器 —— 随 M1 编辑工具一起交付([[2026-08-06-m0-web-frontend]] 范围说明)。
- 真实 IdP/OAuth2 登录 —— `POST /api/v1/dev/tokens` 是 M0/M1 临时方案,标记 TODO(M3 替换)。
- 服务间 mTLS/OAuth2 client-credentials(asset-worker → studio-api)—— 当前复用 dev token,标记 TODO(M3 替换)。
- PotreeConverter/多级 LOD —— M0 采用自定义单 LOD 网格分块,真实 LOD 留待性能里程碑评估。

## M1:单人直接 3D 编辑

⏳ 未开始。范围见蓝图 10.2。

## M2:质量与 Lanelet2 闭环

⏳ 未开始。范围见蓝图 10.3。

## M3:APP 审批与机器人交付

⏳ 未开始。范围见蓝图 10.3。
```

- [ ] **Step 2: Commit**

```bash
git add docs/implementation-status.md
git commit -m "docs: 添加 implementation-status 追踪文档"
```

---

### Task 7: README 收尾

**Files:**
- Modify: `README.md`

**Interfaces:**
- Consumes: 全部 M0 子计划产出的命令
- Produces: 面向新加入工程师的完整启动说明,替换 [[2026-08-06-m0-workspace-contracts-compose]] Task 8 写入的临时占位章节。

- [ ] **Step 1: 用完整版本替换 `README.md` 的"启动方式"章节**

```markdown
## 启动方式

### 一键演示(推荐,验证 M0 完整链路)

```bash
cp infra/compose/.env.example infra/compose/.env  # 首次运行需要
pnpm install
pnpm run demo:m0
```

命令会构建并启动 PostGIS、MinIO、`studio-api`、`asset-worker`、`studio-web` 五个容器,
灌入去标识化演示点云夹具,最后打印 `SESSION_ID=<uuid>`。打开浏览器访问
`http://localhost:5173/login`,以任意账号 + `MAP_EDITOR` 角色登录,输入该 `SESSION_ID`
即可看到只读三维点云与轨迹。

### 分服务开发

```bash
# 基础设施
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d postgres minio

# contracts 代码生成(前后端共享类型的唯一来源)
pnpm run generate

# studio-api(需要本机 Java 21 + Maven)
mvn -f services/studio-api/pom.xml spring-boot:run

# asset-worker
pnpm --filter @hdmap/asset-worker run dev

# studio-web
pnpm --filter @hdmap/studio-web run dev
```

### 测试

```bash
pnpm run bootstrap                                  # workspace 安装+生成+类型检查+lint
mvn -f services/studio-api/pom.xml test              # studio-api 单元/集成测试(含 Testcontainers)
pnpm --filter @hdmap/asset-worker run test            # asset-worker 单元/集成测试
pnpm --filter @hdmap/studio-web run test              # studio-web 单元/组件测试
pnpm --filter @hdmap/scripts run test                 # 夹具生成器单元测试

# 浏览器级冒烟测试(需要先跑通 demo:m0 拿到 SESSION_ID)
E2E_FIXTURE_SESSION_ID=<session-id> pnpm --filter @hdmap/studio-web run test:e2e
```

当前实现状态与里程碑范围见 [`docs/implementation-status.md`](docs/implementation-status.md)。
```

- [ ] **Step 2: Commit**

```bash
git add README.md
git commit -m "docs: 补全 README 完整启动说明,收尾 M0"
```

---

## M0 完成后交给 M1 计划的契约

- `docs/implementation-status.md` 中的 M0 表格是 M1 计划编写时必须先核对的现状基线。
- `pnpm run demo:m0` 打印的 `SESSION_ID` 格式(`SESSION_ID=<uuid>`,独占一行)是任何后续自动化脚本(CI、其他里程碑的端到端测试)解析会话 ID 的稳定契约,不应更改输出格式而不同步更新消费方。
- M1 编辑功能(编辑锁、操作协议、通道/区域/任务点工具)将需要在 `packages/contracts/openapi/studio-api.yaml` 中新增 `MapRevision`/`SemanticFeature`/`FeatureRelation` 等 schema,并在 `infra/db` 迁移中新增对应表——遵循与本系列计划相同的模式:先扩展 contracts,再实现后端,再接前端。
