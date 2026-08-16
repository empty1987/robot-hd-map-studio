# M0-6: 点云流式 LOD(千万级点云支持) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 `asset-worker` 的点云转换管线从"手搭单层八叉树、8 叶子硬上限、全量 eager load"换成"PDAL+PotreeConverter 生成真正的多分辨率八叉树 + `@pnext/three-loader` 原生流式加载器",让 `studio-web` 能加载、流畅渲染千万级真实园区/校园级 LiDAR 点云。

**Architecture:** 两阶段。转换阶段(`asset-worker`,服务端,非边缘工控机):`parseAsciiPcd` 删除,改为原始 PCD 直接喂给 PDAL(`pdal translate` 转 LAS)→ 官方 PotreeConverter(BSD-2-clause,编译进 `asset-worker` 自己的 Docker 镜像)转出 `metadata.json`+`octree.bin`+`hierarchy.bin` → 上传 MinIO,替换现有 `ChunkManifest` 契约为 `PointCloudManifest`(3 个短时预签名 URL,而非扁平 chunk 列表)。渲染阶段(`studio-web`,浏览器,真正的性能瓶颈):`point-cloud-runtime` 切换到 `@pnext/three-loader` 的 `loading2` 原生流式加载器(`loadOctree`),用可注入的 `getUrl` 钩子把库内部请求映射到短时预签名 URL(不开放 MinIO 公共桶访问),重新启用 LOD 屏幕空间剔除。

**Tech Stack:** 延续既有基线:TypeScript(asset-worker、studio-web)、Spring Boot 3 / Java 21(studio-api)、`@pnext/three-loader` 1.0.0(不升级版本)、Vitest、Docker 多阶段构建。新引入:PDAL(命令行调用,CLAUDE.md 技术选型表已列入)、官方 PotreeConverter(源码编译,BSD-2-clause)。

**Spec:** [docs/superpowers/specs/2026-08-16-m0-6-pointcloud-lod-design.md](../specs/2026-08-16-m0-6-pointcloud-lod-design.md)

## Global Constraints

- 哈希链不变量不受影响:`PointCloudAsset.sha256` 依然是对原始上传 PCD 文件的哈希;sha256 校验必须在 PDAL/PotreeConverter 之前完成。
- 短时会话级授权访问不变量必须保持:`metadata.json`/`octree.bin`/`hierarchy.bin` 三个文件必须走预签名 URL 访问,不允许开放 MinIO 桶公共读权限。
- 失败零副作用:PDAL 或 PotreeConverter 进程非零退出码时,复用现有 `processAsset` 的"任何写入前失败,不产生半成品 manifest、不回调 studio-api"模式。
- 不新增服务/进程间通信:PDAL、PotreeConverter 都以子进程方式在 `asset-worker` 自己的容器内调用。
- 契约先行:先改 `packages/contracts/openapi/studio-api.yaml` 并重新生成类型,再改后端实现,再接前端。
- 前端模块边界不变:`point-cloud-runtime` 仍是 manifest/块调度/LOD/射线拾取的唯一归属模块。
- `PotreeConverter` 转换的采样策略默认用 `random`(转换速度优先,`poisson` 质量更好但慢,作为可配置项保留)。
- `loading2` 的 `NodeLoader`/`OctreeLoader` 请求 `hierarchy.bin`/`octree.bin` 时,传给 `getUrl(url)` 的 `url` 参数是 `basePath` 拼接文件名后的完整字符串(不是裸文件名),`getUrl` 实现必须用"以文件名结尾"匹配,不能用精确匹配。`metadata.json` 不走 `getUrl`,由库直接 `xhrRequest(url)` 请求传入 `.load(url)` 的那个 URL 本身。
- 所有新增/修改的 asset-worker 单元测试禁止依赖真机安装的 PDAL/PotreeConverter 二进制——`pcdToLas`/`convertToOctree` 通过依赖注入到 `processAsset()`,自动化测试(含 `processAsset.integration.test.ts`)用 fake 实现替换,不 spawn 真实进程;真实二进制只在 Docker 镜像里存在,验证方式是后续任务里的人工 runbook,不是 vitest。

---

## 文件结构总览

```text
packages/contracts/
├── openapi/studio-api.yaml                        # ChunkManifest/ChunkDescriptor → PointCloudManifest/PotreeAssetLocation(Modify)
├── src/index.ts                                    # 类型导出更新(Modify)
└── src/__typecheck__/pointcloud.typecheck.ts       # 新增(Create)

services/asset-worker/
├── Dockerfile                                       # 多阶段构建加 PDAL + PotreeConverter 编译(Modify)
├── src/pcdToLas.ts                                  # 新增
├── src/convertToOctree.ts                           # 新增
├── src/processAsset.ts                              # 重新编排(Modify)
├── src/server.ts                                    # 接入真实 pcdToLas/convertToOctree 依赖(Modify)
├── src/chunking.ts                                  # 删除
├── src/pcdParser.ts                                 # 删除
└── test/
    ├── pcdToLas.test.ts                              # 新增
    ├── convertToOctree.test.ts                       # 新增
    ├── processAsset.integration.test.ts              # 改用 fake pcdToLas/convertToOctree(Modify)
    ├── chunking.test.ts                              # 删除
    └── pcdParser.test.ts                              # 删除

services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/
└── ManifestController.java                          # PointCloudManifest + 3 URI 预签名(Modify)
services/studio-api/src/test/java/com/hdmapstudio/studioapi/
└── ManifestApiIntegrationTest.java                   # 改断言新契约形状(Modify)

apps/studio-web/src/point-cloud-runtime/
├── potreeUrlResolver.ts                              # 新增
├── loadStreamingOctree.ts                            # 新增(替代 loadPointCloudOctree.ts)
├── buildPointCloudOctree.ts / .test.ts               # 删除
├── octreeAdapter.ts / .test.ts                       # 删除
├── chunkLoader.ts / .test.ts                         # 删除
├── loadingStatsStore.ts                              # 删除
└── loadPointCloudOctree.ts / .test.ts                # 删除

apps/studio-web/src/scene-renderer/
├── SceneCanvas.tsx                                   # 接入新加载器、恢复 LOD 剔除、新进度来源(Modify)
├── StatusBar.tsx                                     # 进度指标改造(Modify)
└── StatusBar.test.tsx                                # 改测试(Modify)

docs/
├── runbooks/m0-6-pointcloud-lod-validation.md         # 新增:人工验证 runbook
└── implementation-status.md                           # 新增 M0-6 记录(Modify)
```

---

### Task 1: 契约扩展 —— `PointCloudManifest`/`PotreeAssetLocation` 取代 `ChunkManifest`/`ChunkDescriptor`

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Modify: `packages/contracts/src/index.ts`
- Create: `packages/contracts/src/__typecheck__/pointcloud.typecheck.ts`

**Interfaces:**
- Produces: TS 类型 `PointCloudManifest`(`pointCloudAssetId`/`srid`/`origin`/`boundingBox`/`potree`/`trajectory`)、`PotreeAssetLocation`(`metadataUri`/`octreeUri`/`hierarchyUri`);Java 生成类 `com.hdmapstudio.studioapi.contracts.{PointCloudManifest,PotreeAssetLocation}`——Task 4(asset-worker)、Task 6(studio-api ManifestController)、Task 7/8(studio-web)都直接使用这两个类型,不重新定义。`boundingBox` 复用现有 `ChunkDescriptor.boundingBox` 已经用过的 `[minX,minY,minZ,maxX,maxY,maxZ]` 六元组格式,保持前端读取方式一致。

- [ ] **Step 1: 找到 `packages/contracts/openapi/studio-api.yaml` 里的 `ChunkDescriptor`/`ChunkManifest` schema 定义,整体删除,原地替换成新 schema**

找到(约在文件第 628-687 行附近,以实际内容为准):
```yaml
    ChunkDescriptor:
      type: object
      required: [chunkId, lod, boundingBox, pointCount, uri]
      properties:
        chunkId:
          type: string
        lod:
          type: integer
          minimum: 0
        boundingBox:
          type: array
          minItems: 6
          maxItems: 6
          items:
            type: number
          description: "[minX, minY, minZ, maxX, maxY, maxZ]"
        pointCount:
          type: integer
        uri:
          type: string
          description: 短时预签名访问 URL
```

改为:
```yaml
    PotreeAssetLocation:
      type: object
      required: [metadataUri, octreeUri, hierarchyUri]
      properties:
        metadataUri:
          type: string
          description: PotreeConverter 产出的 metadata.json,短时预签名访问 URL
        octreeUri:
          type: string
          description: PotreeConverter 产出的 octree.bin,短时预签名访问 URL
        hierarchyUri:
          type: string
          description: PotreeConverter 产出的 hierarchy.bin,短时预签名访问 URL
```

然后找到:
```yaml
    ChunkManifest:
      type: object
      required: [pointCloudAssetId, srid, origin, chunks, trajectory]
      properties:
        pointCloudAssetId:
          type: string
          format: uuid
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"
        chunks:
          type: array
          items:
            $ref: "#/components/schemas/ChunkDescriptor"
        trajectory:
          type: array
          items:
            $ref: "#/components/schemas/TrajectoryKeyframe"
```

改为:
```yaml
    PointCloudManifest:
      type: object
      required: [pointCloudAssetId, srid, origin, boundingBox, potree, trajectory]
      properties:
        pointCloudAssetId:
          type: string
          format: uuid
        srid:
          type: integer
        origin:
          $ref: "#/components/schemas/CoordinateOrigin"
        boundingBox:
          type: array
          minItems: 6
          maxItems: 6
          items:
            type: number
          description: "[minX, minY, minZ, maxX, maxY, maxZ],取自 PotreeConverter metadata.json 的 boundingBox,供前端初始取景使用,不需要等八叉树加载完成"
        potree:
          $ref: "#/components/schemas/PotreeAssetLocation"
        trajectory:
          type: array
          items:
            $ref: "#/components/schemas/TrajectoryKeyframe"
```

- [ ] **Step 2: 全局搜索 `studio-api.yaml` 里其余引用 `ChunkManifest`/`ChunkDescriptor` 的地方(`/map-sessions/{sessionId}/point-cloud/manifest` 路径的响应 schema),把 `$ref` 从 `ChunkManifest` 改成 `PointCloudManifest`**

找到:
```yaml
        "200":
          description: manifest 已就绪
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ChunkManifest"
```

改为:
```yaml
        "200":
          description: manifest 已就绪
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/PointCloudManifest"
```

- [ ] **Step 3: 更新 `packages/contracts/src/index.ts`**

找到:
```typescript
export type ChunkDescriptor = components["schemas"]["ChunkDescriptor"];
export type TrajectoryKeyframe = components["schemas"]["TrajectoryKeyframe"];
export type ChunkManifest = components["schemas"]["ChunkManifest"];
```

改为:
```typescript
export type PotreeAssetLocation = components["schemas"]["PotreeAssetLocation"];
export type TrajectoryKeyframe = components["schemas"]["TrajectoryKeyframe"];
export type PointCloudManifest = components["schemas"]["PointCloudManifest"];
```

- [ ] **Step 4: 创建 `packages/contracts/src/__typecheck__/pointcloud.typecheck.ts`**

```typescript
import type { PointCloudManifest, PotreeAssetLocation } from "../index.js";

// 断言:PotreeAssetLocation 是三个短时预签名 URL 字段,不是 chunk 列表。
const location: PotreeAssetLocation = {
  metadataUri: "https://minio.local/bucket/manifests/asset-1/potree/metadata.json?X-Amz-Signature=abc",
  octreeUri: "https://minio.local/bucket/manifests/asset-1/potree/octree.bin?X-Amz-Signature=abc",
  hierarchyUri: "https://minio.local/bucket/manifests/asset-1/potree/hierarchy.bin?X-Amz-Signature=abc",
};

// 断言:PointCloudManifest 携带 boundingBox(六元组)供前端初始取景,不依赖八叉树加载完成。
const manifest: PointCloudManifest = {
  pointCloudAssetId: "11111111-1111-1111-1111-111111111111",
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  boundingBox: [0, 0, 0, 100, 100, 10],
  potree: location,
  trajectory: [],
};

void manifest;
```

- [ ] **Step 5: 运行 TS 契约生成与类型检查**

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: 无错误退出。

- [ ] **Step 6: 全仓库搜索还引用 `ChunkManifest`/`ChunkDescriptor` 的 TS/Java 代码,列出清单(本任务不修这些引用点,后续任务各自处理,这里只是确认没有遗漏)**

Run: `grep -rn "ChunkManifest\|ChunkDescriptor" --include="*.ts" --include="*.tsx" --include="*.java" apps services packages | grep -v node_modules`
Expected: 输出的每一处都能对应到 Task 4/6/7/8 里会修改的文件(`processAsset.ts`、`server.ts`、`ManifestController.java`、`ManifestApiIntegrationTest.java`、`loadPointCloudOctree.ts` 及其测试、`octreeAdapter.ts` 及其测试、`SceneCanvas.tsx`)。如果发现清单外的文件也引用了这两个类型,记下文件路径,在对应任务里一并处理。

- [ ] **Step 7: Commit**

```bash
git add packages/contracts/openapi/studio-api.yaml packages/contracts/src/index.ts \
  packages/contracts/src/__typecheck__/pointcloud.typecheck.ts
git commit -m "feat(contracts): PointCloudManifest/PotreeAssetLocation 取代 ChunkManifest/ChunkDescriptor"
```

**注意:此时全仓库处于编译失败状态**(`ChunkManifest`/`ChunkDescriptor` 已被删除但还有代码引用它们)。这是预期的中间状态,后续任务会逐个修复引用点。不要在这个任务里尝试让全仓库 `pnpm run bootstrap`/`mvn test` 通过——那要等 Task 8 全部完成后才成立。

---

### Task 2: asset-worker —— `pcdToLas.ts`(PDAL 封装)

**Files:**
- Create: `services/asset-worker/src/pcdToLas.ts`
- Create: `services/asset-worker/test/pcdToLas.test.ts`

**Interfaces:**
- Produces: `pcdToLas(options: PcdToLasOptions): Promise<void>`,`PcdToLasOptions = {inputPcdPath: string, outputLasPath: string}`——Task 4 的 `processAsset.ts` 通过依赖注入调用这个函数(不直接 import,函数本身作为 `ProcessAssetDeps.pcdToLas` 的默认实现,在 Task 5 的 `server.ts` 里接入)。

**已验证的确切命令行**(来自 PDAL 官方文档 `doc/apps/translate.md`:"If no `--reader` or `--writer` type are given, PDAL will attempt to infer the correct drivers from the input and output file name extensions respectively"):`pdal translate <input.pcd> <output.las>`,纯扩展名推断,不需要显式 `--reader`/`--writer` 参数。

- [ ] **Step 1: 写失败测试(RED)**

```typescript
import { spawn } from "node:child_process";
import { EventEmitter } from "node:events";
import { afterEach, describe, expect, it, vi } from "vitest";
import { pcdToLas } from "../src/pcdToLas.js";

vi.mock("node:child_process", () => ({ spawn: vi.fn() }));

function fakeChildProcess() {
  const child = new EventEmitter() as EventEmitter & {
    stdout: EventEmitter;
    stderr: EventEmitter;
  };
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  return child;
}

describe("pcdToLas", () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it("spawns `pdal translate <input> <output>` and resolves on exit code 0", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.emit("close", 0);

    await expect(promise).resolves.toBeUndefined();
    expect(spawn).toHaveBeenCalledWith(
      "pdal",
      ["translate", "/tmp/work/input.pcd", "/tmp/work/input.las"],
      expect.anything(),
    );
  });

  it("rejects with stderr content when pdal exits non-zero", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.stderr.emit("data", Buffer.from("readers.pcd: unable to open file"));
    child.emit("close", 1);

    await expect(promise).rejects.toThrow(/pdal translate 失败.*退出码 1.*readers\.pcd/s);
  });

  it("rejects when the spawned process itself errors (e.g. pdal not found)", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.emit("error", new Error("spawn pdal ENOENT"));

    await expect(promise).rejects.toThrow(/spawn pdal ENOENT/);
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/pcdToLas.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `src/pcdToLas.ts`**

```typescript
import { spawn } from "node:child_process";

export interface PcdToLasOptions {
  inputPcdPath: string;
  outputLasPath: string;
}

/**
 * 调用 PDAL CLI 把 ASCII PCD 转成 LAS——PotreeConverter 2.0 只吃 LAS/LAZ,不直接
 * 支持 PCD(已在设计规格里用官方文档核实过)。`pdal translate <input> <output>`
 * 靠文件扩展名自动推断 reader/writer(PDAL 官方文档明确说明),不需要显式指定
 * `--reader readers.pcd --writer writers.las`。
 */
export function pcdToLas(options: PcdToLasOptions): Promise<void> {
  return new Promise((resolve, reject) => {
    const child = spawn("pdal", ["translate", options.inputPcdPath, options.outputLasPath]);

    let stderr = "";
    child.stderr.on("data", (chunk: Buffer) => {
      stderr += chunk.toString("utf-8");
    });

    child.on("error", (error) => {
      reject(error);
    });

    child.on("close", (code) => {
      if (code === 0) {
        resolve();
        return;
      }
      reject(new Error(`pdal translate 失败,退出码 ${code}: ${stderr}`));
    });
  });
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/pcdToLas.test.ts`
Expected: PASS(3 tests)。

- [ ] **Step 5: Commit**

```bash
git add services/asset-worker/src/pcdToLas.ts services/asset-worker/test/pcdToLas.test.ts
git commit -m "feat(asset-worker): PDAL 封装,ASCII PCD 转 LAS"
```

---

### Task 3: asset-worker —— `convertToOctree.ts`(PotreeConverter 封装)

**Files:**
- Create: `services/asset-worker/src/convertToOctree.ts`
- Create: `services/asset-worker/test/convertToOctree.test.ts`

**Interfaces:**
- Produces: `convertToOctree(options: ConvertToOctreeOptions): Promise<OctreeConversionResult>`,`ConvertToOctreeOptions = {inputLasPath: string, outputDir: string, samplingMethod?: SamplingMethod}`,`SamplingMethod = "poisson" | "poisson_average" | "random"`,`OctreeConversionResult = {metadataPath: string, octreePath: string, hierarchyPath: string}`——Task 4 的 `processAsset.ts` 通过依赖注入调用。

**已验证的确切命令行**(来自 PotreeConverter 源码 `Converter/src/main.cpp` 的 `parseArguments`,不是猜测的 flag 名):
```
PotreeConverter <input.las> -o <outputDir> -m <poisson|poisson_average|random>
```
`-m`/`--method` 的合法值确认为 `poisson`(库默认值,不是我们的默认值)、`poisson_average`、`random` 三种,拼写与源码逐字一致。产出的 `metadata.json`/`octree.bin`/`hierarchy.bin` 直接位于 `outputDir` 下(README 示例 `"../pointclouds/D/temp/test/metadata.json"` 与 `loading2/octree-loader.ts` 里 `HIERARCHY_FILE`/`OCTREE_FILE` 均为不带子目录前缀的单层文件名,两者一致)。

- [ ] **Step 1: 写失败测试(RED)**

```typescript
import { spawn } from "node:child_process";
import { EventEmitter } from "node:events";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { convertToOctree } from "../src/convertToOctree.js";

vi.mock("node:child_process", () => ({ spawn: vi.fn() }));

function fakeChildProcess() {
  const child = new EventEmitter() as EventEmitter & {
    stdout: EventEmitter;
    stderr: EventEmitter;
  };
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  return child;
}

describe("convertToOctree", () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it("spawns PotreeConverter with -m random by default and resolves output paths", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
    });
    child.emit("close", 0);

    await expect(promise).resolves.toEqual({
      metadataPath: join("/tmp/work/octree", "metadata.json"),
      octreePath: join("/tmp/work/octree", "octree.bin"),
      hierarchyPath: join("/tmp/work/octree", "hierarchy.bin"),
    });
    expect(spawn).toHaveBeenCalledWith(
      "PotreeConverter",
      ["/tmp/work/input.las", "-o", "/tmp/work/octree", "-m", "random"],
      expect.anything(),
    );
  });

  it("honors an explicit samplingMethod override", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
      samplingMethod: "poisson",
    });
    child.emit("close", 0);
    await promise;

    expect(spawn).toHaveBeenCalledWith(
      "PotreeConverter",
      ["/tmp/work/input.las", "-o", "/tmp/work/octree", "-m", "poisson"],
      expect.anything(),
    );
  });

  it("rejects with stderr content when PotreeConverter exits non-zero", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
    });
    child.stderr.emit("data", Buffer.from("ERROR: could not open input.las"));
    child.emit("close", 1);

    await expect(promise).rejects.toThrow(/PotreeConverter 失败.*退出码 1.*could not open/s);
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/convertToOctree.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `src/convertToOctree.ts`**

```typescript
import { spawn } from "node:child_process";
import { join } from "node:path";

export type SamplingMethod = "poisson" | "poisson_average" | "random";

export interface ConvertToOctreeOptions {
  inputLasPath: string;
  outputDir: string;
  /** 默认 "random"(转换速度优先);PotreeConverter 自身默认是 "poisson"(质量更好但慢)。 */
  samplingMethod?: SamplingMethod;
}

export interface OctreeConversionResult {
  metadataPath: string;
  octreePath: string;
  hierarchyPath: string;
}

/**
 * 调用官方 PotreeConverter 2.0(BSD-2-clause,编译进本服务的 Docker 镜像)把 LAS
 * 转成流式八叉树三件套。命令行参数确认自源码 `Converter/src/main.cpp` 的
 * `parseArguments`(`-i/--source`/`-o/--outdir`/`-m/--method`),不是从 README 猜的。
 * 产物固定是 `outputDir` 下的 `metadata.json`/`octree.bin`/`hierarchy.bin` 三个文件,
 * 与 `@pnext/three-loader` 的 `loading2/octree-loader.ts` 里 `HIERARCHY_FILE`/
 * `OCTREE_FILE` 常量(不带子目录前缀)完全对应。
 */
export function convertToOctree(options: ConvertToOctreeOptions): Promise<OctreeConversionResult> {
  const samplingMethod = options.samplingMethod ?? "random";

  return new Promise((resolve, reject) => {
    const child = spawn("PotreeConverter", [
      options.inputLasPath,
      "-o",
      options.outputDir,
      "-m",
      samplingMethod,
    ]);

    let stderr = "";
    child.stderr.on("data", (chunk: Buffer) => {
      stderr += chunk.toString("utf-8");
    });

    child.on("error", (error) => {
      reject(error);
    });

    child.on("close", (code) => {
      if (code === 0) {
        resolve({
          metadataPath: join(options.outputDir, "metadata.json"),
          octreePath: join(options.outputDir, "octree.bin"),
          hierarchyPath: join(options.outputDir, "hierarchy.bin"),
        });
        return;
      }
      reject(new Error(`PotreeConverter 失败,退出码 ${code}: ${stderr}`));
    });
  });
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/convertToOctree.test.ts`
Expected: PASS(3 tests)。

- [ ] **Step 5: Commit**

```bash
git add services/asset-worker/src/convertToOctree.ts services/asset-worker/test/convertToOctree.test.ts
git commit -m "feat(asset-worker): PotreeConverter 封装,LAS 转流式八叉树"
```

---

### Task 4: asset-worker —— `processAsset.ts` 重新编排 + 删除旧分块逻辑

**Files:**
- Modify: `services/asset-worker/src/processAsset.ts`
- Modify: `services/asset-worker/test/processAsset.integration.test.ts`
- Delete: `services/asset-worker/src/chunking.ts`
- Delete: `services/asset-worker/src/pcdParser.ts`
- Delete: `services/asset-worker/test/chunking.test.ts`
- Delete: `services/asset-worker/test/pcdParser.test.ts`

**Interfaces:**
- Consumes: Task 1 的 `PointCloudManifest`(`@hdmap/contracts`);Task 2 的 `pcdToLas`;Task 3 的 `convertToOctree`。
- Produces: `ProcessAssetDeps` 新增 `pcdToLas`/`convertToOctree` 两个依赖注入字段(类型分别是 `typeof import("./pcdToLas.js").pcdToLas`/`typeof import("./convertToOctree.js").convertToOctree`);`ProcessAssetRequest` 新增可选字段 `samplingMethod?: SamplingMethod`——Task 5 的 `server.ts` 用真实实现构造这两个依赖;本任务的测试用 fake 实现,不依赖真实二进制。

**关键设计点(不是照抄 M0-3 原逻辑,是本任务要做的重新编排)**:
1. `parseAsciiPcd`/`chunking.ts` 整个删除——PDAL 直接读原始 PCD 文件,不需要我们自己的解析器/分块器。
2. 原始 PCD 下载后 sha256 校验(不变),校验通过后写入本地临时目录,交给 `pcdToLas` → `convertToOctree`。
3. 用 `fs/promises.mkdtemp` 建临时工作目录,`finally` 块里 `fs.rm(..., {recursive:true, force:true})` 清理,不管成功失败都不留垃圾文件。
4. 读取 `convertToOctree` 产出的 `metadata.json` 内容,取其中的 `boundingBox.min`/`boundingBox.max` 拼成六元组,填进我们自己的 `PointCloudManifest.boundingBox` 字段(不是重新计算,是复用 PotreeConverter 已经算好的结果)。
5. 上传 `metadata.json`/`octree.bin`/`hierarchy.bin` 三个文件到 `manifests/{assetId}/potree/` 前缀下,原始文件名不变;`PointCloudManifest` 本身(不是 PotreeConverter 的 `metadata.json`)依然按 `manifests/{assetId}/manifest.json` 这个既有路径约定上传,和 Task 1 之前的 `ManifestController` 读取逻辑衔接。

- [ ] **Step 1: 删除旧模块与其测试**

```bash
git rm services/asset-worker/src/chunking.ts services/asset-worker/src/pcdParser.ts \
  services/asset-worker/test/chunking.test.ts services/asset-worker/test/pcdParser.test.ts
```

- [ ] **Step 2: 改写 `test/processAsset.integration.test.ts`,用 fake `pcdToLas`/`convertToOctree`(不 spawn 真实进程),验证新编排逻辑**

用以下内容整体替换该文件:

```typescript
import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { mkdir, readFileSync, writeFileSync } from "node:fs";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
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
    JSON.stringify({ boundingBox: { min: [0, 0, 0], max: [1, 1, 1] } }),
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
      tmpDirsSeen.push(options.outputLasPath.substring(0, options.outputLasPath.lastIndexOf("/")));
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
});
```

- [ ] **Step 3: 运行测试验证失败(RED,因为 `processAsset.ts` 还没改)**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/processAsset.integration.test.ts`
Expected: FAIL(类型不匹配 / `ProcessAssetDeps` 缺少 `pcdToLas`/`convertToOctree` 字段)。

- [ ] **Step 4: 重写 `src/processAsset.ts`**

用以下内容整体替换该文件:

```typescript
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

const UUID_SHAPE_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function assertValidAssetId(assetId: string): void {
  if (typeof assetId !== "string" || !UUID_SHAPE_PATTERN.test(assetId)) {
    throw new InvalidAssetIdError(assetId);
  }
}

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

function assertValidTrajectory(trajectory: unknown): asserts trajectory is TrajectoryKeyframe[] {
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
  boundingBox: { min: [number, number, number]; max: [number, number, number] };
}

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
    const boundingBox: [number, number, number, number, number, number] = [
      ...potreeMetadata.boundingBox.min,
      ...potreeMetadata.boundingBox.max,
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

    const manifest: PointCloudManifest = {
      pointCloudAssetId: request.assetId,
      srid: request.srid,
      origin: request.origin,
      boundingBox,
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
```

- [ ] **Step 5: 运行测试验证通过**

Run: `pnpm --filter @hdmap/asset-worker exec vitest run test/processAsset.integration.test.ts`
Expected: PASS(5 tests)。

- [ ] **Step 6: Commit**

```bash
git add services/asset-worker/src/processAsset.ts services/asset-worker/test/processAsset.integration.test.ts \
  services/asset-worker/src/chunking.ts services/asset-worker/src/pcdParser.ts \
  services/asset-worker/test/chunking.test.ts services/asset-worker/test/pcdParser.test.ts
git commit -m "feat(asset-worker): processAsset 改用 PDAL+PotreeConverter 编排,删除旧分块逻辑"
```

---

### Task 5: asset-worker —— Dockerfile 编译 PDAL/PotreeConverter + `server.ts` 接入真实依赖

**Files:**
- Modify: `services/asset-worker/Dockerfile`
- Modify: `services/asset-worker/src/server.ts`

**Interfaces:**
- Consumes: Task 2 的 `pcdToLas`,Task 3 的 `convertToOctree`,Task 4 的 `processAsset`/`ProcessAssetDeps`。
- Produces: `buildServer()` 用真实的 `pcdToLas`/`convertToOctree` 构造 `ProcessAssetDeps`,供生产环境使用;镜像里 `pdal`/`PotreeConverter` 两个二进制都在 `PATH` 上。

**已验证的构建依赖**(来自 PotreeConverter 顶层 `CMakeLists.txt`):C++20、CMake ≥ 3.16、`Threads`(标准 pthread)、`TBB`(Intel Threading Building Blocks,系统依赖,Debian/Ubuntu 包名 `libtbb-dev`);LASzip 与 Brotli 是仓库里直接vendor 的子目录(`Converter/libs/laszip`/`Converter/libs/brotli`,不是 git submodule,普通 `git clone` 就能拿到,不需要 `--recursive`)。

- [ ] **Step 1: 修改 `Dockerfile`,新增编译阶段并把产物拷进运行时镜像**

用以下内容整体替换该文件:

```dockerfile
FROM node:20-slim AS build
WORKDIR /workspace
COPY pnpm-workspace.yaml package.json ./
COPY packages/contracts packages/contracts
COPY services/asset-worker services/asset-worker
RUN corepack enable && corepack prepare pnpm@9.12.0 --activate
RUN pnpm install --frozen-lockfile=false
RUN pnpm --filter @hdmap/contracts run generate
RUN pnpm --filter @hdmap/asset-worker run build

# 编译阶段:PDAL 通过 apt 安装(Debian 官方仓库自带,不需要从源码编译);
# PotreeConverter 从源码编译(BSD-2-clause,没有官方 Docker 镜像/预编译 Linux 二进制)。
FROM debian:bookworm-slim AS potree-converter-build
RUN apt-get update && apt-get install -y --no-install-recommends \
    git ca-certificates cmake g++ libtbb-dev \
    && rm -rf /var/lib/apt/lists/*
# --depth 1 只拉最新提交,不需要完整历史;develop 分支是当前 PotreeConverter 的
# 默认分支(仓库还没有打 tag 的稳定 release,已在设计阶段确认)。
RUN git clone --depth 1 --branch develop https://github.com/potree/PotreeConverter.git /tmp/potree-converter
WORKDIR /tmp/potree-converter/build
RUN cmake .. && make -j"$(nproc)"

FROM node:20-slim
# pnpm 工作区在 node_modules 下用符号链接指向仓库根 node_modules/.pnpm 存储区
# 以及 packages/contracts 源码目录(相对路径带层级),因此运行阶段必须保留与
# 构建阶段一致的目录深度(/workspace/services/asset-worker),不能拍平到 /app
WORKDIR /workspace/services/asset-worker
# 健康检查依赖 wget;node:20-slim 基础镜像默认不含 wget/curl。
# pdal 直接用 Debian 官方仓库的包(不从源码编译,和 PotreeConverter 不同)。
# libtbb12 是 PotreeConverter 编译产物运行时依赖的动态库,必须装,不能只在编译阶段有。
RUN apt-get update && apt-get install -y --no-install-recommends wget pdal libtbb12 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=potree-converter-build /tmp/potree-converter/build/PotreeConverter /usr/local/bin/PotreeConverter
COPY --from=build /workspace/node_modules /workspace/node_modules
COPY --from=build /workspace/packages/contracts /workspace/packages/contracts
COPY --from=build /workspace/services/asset-worker/dist ./dist
COPY --from=build /workspace/services/asset-worker/node_modules ./node_modules
COPY --from=build /workspace/services/asset-worker/package.json ./package.json
EXPOSE 4000
CMD ["node", "dist/server.js"]
```

- [ ] **Step 2: 修改 `src/server.ts`,接入真实 `pcdToLas`/`convertToOctree`**

找到:
```typescript
import Fastify from "fastify";
import { pathToFileURL } from "node:url";
import { StorageClient } from "./storageClient.js";
import { StudioApiClient } from "./studioApiClient.js";
import {
  processAsset,
  Sha256MismatchError,
  InvalidAssetIdError,
  InvalidTrajectoryError,
  type ProcessAssetRequest,
} from "./processAsset.js";
```

改为:
```typescript
import Fastify from "fastify";
import { pathToFileURL } from "node:url";
import { StorageClient } from "./storageClient.js";
import { StudioApiClient } from "./studioApiClient.js";
import { pcdToLas } from "./pcdToLas.js";
import { convertToOctree } from "./convertToOctree.js";
import {
  processAsset,
  Sha256MismatchError,
  InvalidAssetIdError,
  InvalidTrajectoryError,
  type ProcessAssetRequest,
} from "./processAsset.js";
```

找到:
```typescript
      const manifest = await processAsset(request.body, { storage, studioApi });
```

改为:
```typescript
      const manifest = await processAsset(request.body, {
        storage,
        studioApi,
        pcdToLas,
        convertToOctree,
      });
```

- [ ] **Step 3: 运行 typecheck 确认接线正确**

Run: `pnpm --filter @hdmap/asset-worker run typecheck`
Expected: 0 errors。

- [ ] **Step 4: 运行全量单元测试(不含 Docker 构建验证,那是下一步)**

Run: `pnpm --filter @hdmap/asset-worker run test`
Expected: 全部通过(Task 2/3/4 新增测试 + 既有测试,无回归)。

- [ ] **Step 5: 验证 Docker 镜像能编译成功(这一步会真正联网拉取 PotreeConverter 源码并编译,预计几分钟)**

Run: `docker build -f services/asset-worker/Dockerfile -t hdmap-asset-worker-test .`
Expected: `BUILD SUCCESS`。如果 `apt-get install pdal` 失败(比如 Debian bookworm 仓库里的包名不叫 `pdal`,或者需要额外的仓库源),或者 PotreeConverter 编译因为缺某个头文件报错,**不要绕过或删掉这一步验证去"先让测试过"**——这是本任务真正要验证的东西,照实记录实际报错信息,调整 Dockerfile 直到编译通过为止(比如换成 `pdal-tools`/添加 `find_package` 缺的依赖包名等,具体以实际报错为准)。

- [ ] **Step 6: 启动镜像容器,确认两个二进制都能正常调用**

Run: `docker run --rm hdmap-asset-worker-test sh -c "pdal --version && PotreeConverter --help"`
Expected: 两条命令都有正常输出(版本号 / usage 说明),不报 "command not found"。

- [ ] **Step 7: Commit**

```bash
git add services/asset-worker/Dockerfile services/asset-worker/src/server.ts
git commit -m "feat(asset-worker): Dockerfile 编译 PDAL/PotreeConverter,server.ts 接入真实依赖"
```

---

### Task 6: studio-api —— `ManifestController` 改造为 `PointCloudManifest` + 3 URI 预签名

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestController.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/ManifestApiIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1 生成的 `com.hdmapstudio.studioapi.contracts.{PointCloudManifest,PotreeAssetLocation}`。
- Produces: `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 返回 `PointCloudManifest`,其中 `potree.{metadataUri,octreeUri,hierarchyUri}` 都是短时预签名 URL——Task 7/8(studio-web)直接消费这个响应形状。

- [ ] **Step 1: 先看一眼现有集成测试文件,确认要改的具体断言位置**

Run: `grep -n "ChunkManifest\|getChunks\|ChunkDescriptor" services/studio-api/src/test/java/com/hdmapstudio/studioapi/ManifestApiIntegrationTest.java`

把每一处 `manifest.getChunks()`/构造 `ChunkDescriptor` 的地方记下来,下一步要对应替换成 `manifest.getPotree()`/构造 `PotreeAssetLocation`。

- [ ] **Step 2: 修改 `ManifestController.java`**

找到 import 区:
```java
import com.hdmapstudio.studioapi.contracts.ChunkManifest;
```

改为:
```java
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.contracts.PotreeAssetLocation;
```

找到:
```java
    @GetMapping("/{sessionId}/point-cloud/manifest")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ChunkManifest getManifest(@PathVariable UUID sessionId) {
```

改为:
```java
    @GetMapping("/{sessionId}/point-cloud/manifest")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public PointCloudManifest getManifest(@PathVariable UUID sessionId) {
```

找到:
```java
            String manifestKey = objectKeyFromUri(asset.getManifestUri());
            byte[] manifestBytes;
            try (var stream = internalMinioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
                manifestBytes = stream.readAllBytes();
            }
            ChunkManifest manifest = objectMapper.readValue(manifestBytes, ChunkManifest.class);

            for (var chunk : manifest.getChunks()) {
                String chunkKey = objectKeyFromUri(chunk.getUri());
                String presigned = presignMinioClient.getPresignedObjectUrl(
                        GetPresignedObjectUrlArgs.builder()
                                .method(Method.GET)
                                .bucket(bucket)
                                .object(chunkKey)
                                .expiry(presignedTtlMinutes, TimeUnit.MINUTES)
                                .build());
                chunk.setUri(presigned);
            }
            return manifest;
```

改为:
```java
            String manifestKey = objectKeyFromUri(asset.getManifestUri());
            byte[] manifestBytes;
            try (var stream = internalMinioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
                manifestBytes = stream.readAllBytes();
            }
            PointCloudManifest manifest =
                    objectMapper.readValue(manifestBytes, PointCloudManifest.class);

            PotreeAssetLocation potree = manifest.getPotree();
            potree.setMetadataUri(presign(objectKeyFromUri(potree.getMetadataUri())));
            potree.setOctreeUri(presign(objectKeyFromUri(potree.getOctreeUri())));
            potree.setHierarchyUri(presign(objectKeyFromUri(potree.getHierarchyUri())));
            return manifest;
```

在 `objectKeyFromUri` 方法之前新增一个私有辅助方法(避免三次重复 `GetPresignedObjectUrlArgs.builder()...build()`):
```java
    private String presign(String objectKey) throws MinioException, GeneralSecurityException, IOException {
        return presignMinioClient.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                        .method(Method.GET)
                        .bucket(bucket)
                        .object(objectKey)
                        .expiry(presignedTtlMinutes, TimeUnit.MINUTES)
                        .build());
    }

```

- [ ] **Step 3: 修改 `ManifestApiIntegrationTest.java`,把构造/断言 `ChunkManifest`/`chunks` 的地方换成 `PointCloudManifest`/`potree`**

具体改动依赖 Step 1 记录的位置,统一改动模式是:

原来类似:
```java
ChunkManifest manifest = new ChunkManifest();
manifest.setChunks(List.of(chunkDescriptor));
```

改为:
```java
PointCloudManifest manifest = new PointCloudManifest();
manifest.setBoundingBox(List.of(0.0, 0.0, 0.0, 1.0, 1.0, 1.0));
PotreeAssetLocation potree = new PotreeAssetLocation();
potree.setMetadataUri("s3://bucket/manifests/asset-1/potree/metadata.json");
potree.setOctreeUri("s3://bucket/manifests/asset-1/potree/octree.bin");
potree.setHierarchyUri("s3://bucket/manifests/asset-1/potree/hierarchy.bin");
manifest.setPotree(potree);
```

断言部分类似:
```java
assertThat(response.getPotree().getMetadataUri()).startsWith("http");
assertThat(response.getPotree().getOctreeUri()).startsWith("http");
assertThat(response.getPotree().getHierarchyUri()).startsWith("http");
```

(取代原来遍历 `response.getChunks()` 逐个断言 `chunk.getUri()` 是预签名 URL 的写法。)

- [ ] **Step 4: 运行测试验证通过**

Run: `mvn -f services/studio-api/pom.xml test -Dtest=ManifestApiIntegrationTest -DfailIfNoTests=false`
Expected: 全部通过,无 `ChunkManifest`/`ChunkDescriptor` 相关编译错误。

- [ ] **Step 5: 全量后端测试确认无回归**

Run: `mvn -f services/studio-api/pom.xml test`
Expected: 全部通过。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestController.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/ManifestApiIntegrationTest.java
git commit -m "feat(studio-api): ManifestController 改造为 PointCloudManifest,预签 3 个 Potree 文件 URL"
```

---

### Task 7: studio-web —— `potreeUrlResolver.ts` + `loadStreamingOctree.ts`(新流式加载模块)+ 删除旧模块

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/potreeUrlResolver.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/potreeUrlResolver.test.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/loadStreamingOctree.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.test.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/octreeAdapter.test.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/chunkLoader.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/chunkLoader.test.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts`
- Delete: `apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.test.ts`

**Interfaces:**
- Consumes: Task 1 的 `PotreeAssetLocation`(`@hdmap/contracts`);`@pnext/three-loader` 的 `loadOctree`/`Potree`/`PointCloudOctree`(已是既有依赖,不升级版本)。
- Produces: `createPotreeGetUrl(location): (url: string) => string`——纯函数,独立单测。`loadStreamingOctree(location, fetchImpl?): Promise<PointCloudOctree>`——Task 8 的 `SceneCanvas.tsx` 调用它替代原来的 `loadPointCloudOctree(manifest)`。

**关键设计点**(已在设计规格与真实源码 `octree-loader.ts` 里验证过,不是猜测):
1. `loading2` 请求 `hierarchy.bin`/`octree.bin` 时,传给 `getUrl(url)` 的 `url` 参数是 `basePath` 拼接文件名后的完整字符串,必须用"以文件名结尾"匹配(`url.endsWith("hierarchy.bin")`),不能精确匹配。
2. `metadata.json` 不走 `getUrl`——`loadOctree(url, ...)` 的 `url` 参数本身就是直接拿去 `xhrRequest(url)` 请求的 URL,所以传入 `location.metadataUri`(预签名 URL)即可,不需要额外处理。
3. `PointCloudOctree` 构造函数接受 `PCOGeometry = PointCloudOctreeGeometry | OctreeGeometry` 联合类型,`loading2` 产出的 `OctreeGeometry` 可以直接被同一个类包装,不需要额外适配层。

- [ ] **Step 1: 删除全部旧模块与其测试**

```bash
git rm apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts \
  apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.test.ts \
  apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts \
  apps/studio-web/src/point-cloud-runtime/octreeAdapter.test.ts \
  apps/studio-web/src/point-cloud-runtime/chunkLoader.ts \
  apps/studio-web/src/point-cloud-runtime/chunkLoader.test.ts \
  apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts \
  apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts \
  apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.test.ts
```

- [ ] **Step 2: 写失败测试(RED)—— `potreeUrlResolver.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import type { PotreeAssetLocation } from "@hdmap/contracts";
import { createPotreeGetUrl } from "./potreeUrlResolver.js";

const location: PotreeAssetLocation = {
  metadataUri: "https://minio.local/bucket/manifests/asset-1/potree/metadata.json?sig=meta",
  octreeUri: "https://minio.local/bucket/manifests/asset-1/potree/octree.bin?sig=octree",
  hierarchyUri: "https://minio.local/bucket/manifests/asset-1/potree/hierarchy.bin?sig=hierarchy",
};

describe("createPotreeGetUrl", () => {
  it("resolves a basePath-concatenated path ending in hierarchy.bin to hierarchyUri", () => {
    const getUrl = createPotreeGetUrl(location);
    expect(getUrl("https://minio.local/bucket/manifests/asset-1/potree/hierarchy.bin")).toBe(
      location.hierarchyUri,
    );
  });

  it("resolves a basePath-concatenated path ending in octree.bin to octreeUri", () => {
    const getUrl = createPotreeGetUrl(location);
    expect(getUrl("https://minio.local/bucket/manifests/asset-1/potree/octree.bin")).toBe(
      location.octreeUri,
    );
  });

  it("throws on an unrecognized path instead of silently returning a wrong URL", () => {
    const getUrl = createPotreeGetUrl(location);
    expect(() => getUrl("https://minio.local/bucket/manifests/asset-1/potree/colors.glbin")).toThrow(
      /无法识别的请求路径/,
    );
  });
});
```

- [ ] **Step 3: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/point-cloud-runtime/potreeUrlResolver.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 4: 创建 `potreeUrlResolver.ts`**

```typescript
import type { PotreeAssetLocation } from "@hdmap/contracts";

/**
 * `@pnext/three-loader` 的 `loading2` 原生加载器请求 `octree.bin`/`hierarchy.bin`
 * 时,传给 `getUrl(url)` 钩子的 `url` 是库内部 `basePath` 拼接文件名后的完整字符串
 * (来自 `loadOctree()` 调用时传入的 metadataUri 推导出的 basePath + 文件名),不是
 * 裸文件名——已经用真实源码(`octree-loader.ts` 的 `NodeLoader.loadHierarchy`)核实
 * 过。所以这里用"以哪个文件名结尾"匹配,不用精确匹配,不需要知道 basePath 拼接的
 * 具体细节。`metadata.json` 不经过这个钩子(库直接用 `loadOctree()` 的 url 参数发起
 * 请求),不需要在这里处理。
 */
export function createPotreeGetUrl(
  location: Pick<PotreeAssetLocation, "octreeUri" | "hierarchyUri">,
): (url: string) => string {
  return (url: string) => {
    if (url.endsWith("hierarchy.bin")) {
      return location.hierarchyUri;
    }
    if (url.endsWith("octree.bin")) {
      return location.octreeUri;
    }
    throw new Error(`createPotreeGetUrl: 无法识别的请求路径 "${url}"`);
  };
}
```

- [ ] **Step 5: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/point-cloud-runtime/potreeUrlResolver.test.ts`
Expected: PASS(3 tests)。

- [ ] **Step 6: 创建 `loadStreamingOctree.ts`(不写 Vitest 测试——原因见文件内注释,和 `buildPointCloudOctree.ts`/`SceneCanvas.tsx` 现有的"不写 WebGL 依赖组件测试"约定一致)**

```typescript
import { loadOctree, Potree, PointCloudOctree } from "@pnext/three-loader";
import type { PotreeAssetLocation } from "@hdmap/contracts";
import { createPotreeGetUrl } from "./potreeUrlResolver.js";

/**
 * 编排:PointCloudManifest.potree → @pnext/three-loader 的 loading2 原生流式加载器
 * → 包装成可挂场景的 PointCloudOctree。取代 M0-4/M1-3a 时期手搭单层八叉树的
 * buildPointCloudOctree.ts + planOctree(已删除)——不再需要自己规划八叉树结构、
 * 不再有 8 叶子硬上限、不再全量 eager load。
 *
 * metadata.json 走 loadOctree() 的 url 参数直接请求(不经过 getUrl);
 * octree.bin/hierarchy.bin 经 createPotreeGetUrl 解析成对应的短时预签名 URL,
 * 全程不需要开放 MinIO 桶的公共读权限。
 *
 * 不写 Vitest 测试:loadOctree 内部会创建真实的 Web Worker 池
 * (loading2/worker-pool.ts)做几何解码,依赖浏览器环境,jsdom 无法模拟。
 * 渲染正确性由 Task 8 之后的 e2e/人工验证覆盖。
 */
export async function loadStreamingOctree(
  location: PotreeAssetLocation,
  fetchImpl: typeof fetch = fetch,
): Promise<PointCloudOctree> {
  const getUrl = createPotreeGetUrl(location);
  const geometry = await loadOctree(location.metadataUri, getUrl, fetchImpl);
  const potree = new Potree();
  return new PointCloudOctree(potree, geometry);
}
```

- [ ] **Step 7: 运行 typecheck(此时全仓库还没完全接通,SceneCanvas.tsx 还没改,预期有和 Task 8 相关的编译错误,只需要确认本任务新增/删除的文件本身没有引入新的类型错误)**

Run: `pnpm --filter studio-web exec tsc --noEmit -p tsconfig.json 2>&1 | grep -v "SceneCanvas\|StatusBar"`
Expected: 除了 `SceneCanvas.tsx`/`StatusBar.tsx`(Task 8 处理)相关的错误外,没有其它编译错误。

- [ ] **Step 8: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime/potreeUrlResolver.ts \
  apps/studio-web/src/point-cloud-runtime/potreeUrlResolver.test.ts \
  apps/studio-web/src/point-cloud-runtime/loadStreamingOctree.ts \
  apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts \
  apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.test.ts \
  apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts \
  apps/studio-web/src/point-cloud-runtime/octreeAdapter.test.ts \
  apps/studio-web/src/point-cloud-runtime/chunkLoader.ts \
  apps/studio-web/src/point-cloud-runtime/chunkLoader.test.ts \
  apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts \
  apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts \
  apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.test.ts
git commit -m "feat(studio-web): loadStreamingOctree 接入 @pnext/three-loader 原生流式加载器,删除手搭八叉树逻辑"
```

---

### Task 8: studio-web —— `SceneCanvas.tsx` 接入新加载器 + `StatusBar.tsx` 进度指标改造

**Files:**
- Modify: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`
- Modify: `apps/studio-web/src/scene-renderer/StatusBar.tsx`
- Modify: `apps/studio-web/src/scene-renderer/StatusBar.test.tsx`
- Modify: `apps/studio-web/src/App.tsx`(调整 `StatusBar` 调用点的 props)

**Interfaces:**
- Consumes: Task 1 的 `PointCloudManifest`;Task 7 的 `loadStreamingOctree`。
- Produces: `SceneCanvas` 的 props 从 `{manifest: ChunkManifest}` 改为 `{manifest: PointCloudManifest}`;`StatusBar` 新增 `pointCloudProgress?: number` prop(0-1 之间,取代旧的"区块加载:N/M")。

**关键设计点**:
1. 相机初始取景不再依赖 `planOctree(manifest).rootBoundingBox`(已删除)——改用 `PointCloudManifest.boundingBox`(六元组,Task 4 里 asset-worker 已经把 PotreeConverter 算好的包围盒填进了这个字段),**在点云异步加载完成之前就能同步算出初始相机位置**,和原来的行为(挂载即定好初始视角,不用等数据加载完)保持一致,不产生 UX 回退。
2. 删除 `minNodePixelSize = 0` 这个绕过 LOD 剔除的写法(现在是真正的多分辨率数据,不需要绕过)。
3. 加载进度改用 `PointCloudOctree.progress`(库自带的 getter,0-1 之间)。

- [ ] **Step 1: 修改 `SceneCanvas.tsx`**

用以下内容整体替换该文件:

```tsx
import { useEffect, useRef, useState } from "react";
import { AxesHelper, Box3, Group, type Object3D, PerspectiveCamera, Raycaster, Scene, Vector3, WebGLRenderer } from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { PointCloudManifest } from "@hdmap/contracts";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { buildWaypointMarker } from "./WaypointMarker.js";
import { rayFromClientPoint } from "./pickRay.js";
import { loadStreamingOctree } from "../point-cloud-runtime/loadStreamingOctree.js";
import { pickGround } from "../point-cloud-runtime/pickGround.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { selectEffectiveFeatures, useRevisionStore } from "../revision-store/useRevisionStore.js";

interface SceneCanvasProps {
  manifest: PointCloudManifest;
}

interface View {
  position: { x: number; y: number; z: number };
  target: { x: number; y: number; z: number };
}

function findFeatureId(object: Object3D): string | null {
  let current: Object3D | null = object;
  while (current) {
    if (typeof current.userData.featureId === "string") {
      return current.userData.featureId as string;
    }
    current = current.parent;
  }
  return null;
}

function boundingBoxFromManifest(manifest: PointCloudManifest): Box3 {
  const [minX, minY, minZ, maxX, maxY, maxZ] = manifest.boundingBox;
  return new Box3(new Vector3(minX, minY, minZ), new Vector3(maxX, maxY, maxZ));
}

/**
 * Three.js 场景/相机/渲染循环的挂载点(M0-4 只读基础 + M1-3a 编辑桥接 + M0-6 流式
 * LOD)。点云用 loadStreamingOctree 异步加载 @pnext/three-loader 原生八叉树,每帧
 * 调用 potree.updatePointClouds() 驱动屏幕空间误差剔除与按需加载/卸载——这是库
 * 自带的真实 LOD 行为,不再需要手动关闭(M0-6 之前的 minNodePixelSize=0 绕过已
 * 删除)。相机初始取景直接用 manifest.boundingBox(asset-worker 已经从
 * PotreeConverter 的 metadata.json 里取出来填好),不用等八叉树异步加载完成,
 * 保持"挂载即定好初始视角"的既有行为。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer 与 loading2 内部创建的 Web Worker
 * 池,jsdom 无法模拟。渲染正确性由 Playwright e2e 与人工 runbook 覆盖。
 *
 * 安全:本组件不接收也不处理鉴权 token;manifest.potree 里的三个 URI 是服务端
 * 签发的短时预签名 URL,由 loadStreamingOctree 内部直接 fetch,不经过 React 状态
 * 或持久存储。loadError 仅展示 error.message,不输出点云内容或令牌。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [progress, setProgress] = useState(0);
  const markerGroupRef = useRef<Group | null>(null);
  const pointCloudRef = useRef<PointCloudOctree | null>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }
    const el: HTMLDivElement = container;

    const scene = new Scene();
    scene.add(new AxesHelper(5));
    scene.add(buildTrajectoryLine(manifest.trajectory));
    const markerGroup = new Group();
    scene.add(markerGroup);
    markerGroupRef.current = markerGroup;

    const camera = new PerspectiveCamera(60, el.clientWidth / el.clientHeight, 0.1, 100_000);

    const rootBoundingBox = boundingBoxFromManifest(manifest);
    const initialView = computeResetView(rootBoundingBox);
    camera.position.copy(initialView.position);
    camera.lookAt(initialView.target);

    const renderer = new WebGLRenderer({ antialias: true });
    renderer.setSize(el.clientWidth, el.clientHeight);
    el.appendChild(renderer.domElement);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.target.copy(initialView.target);
    controls.enableDamping = true;

    function applyView(view: View) {
      camera.position.set(view.position.x, view.position.y, view.position.z);
      controls.target.set(view.target.x, view.target.y, view.target.z);
      controls.update();
    }

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Home") {
        applyView(initialView);
      } else if (event.key === "r" || event.key === "R") {
        const trajectoryView = computeTrajectoryFocusView(
          trajectoryPositions(manifest.trajectory),
        );
        if (trajectoryView) {
          applyView(trajectoryView);
        }
      }
    }
    window.addEventListener("keydown", handleKeyDown);

    const potree = new Potree();
    let disposed = false;
    let frameId: number;

    loadStreamingOctree(manifest.potree)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloudRef.current = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        setLoadError(error instanceof Error ? error.message : String(error));
      });

    function handleClick(event: MouseEvent) {
      const mode = useToolStore.getState().mode;
      const ray = rayFromClientPoint(camera, renderer.domElement, event.clientX, event.clientY);

      if (mode === "create-waypoint") {
        const pointCloud = pointCloudRef.current;
        if (!pointCloud) {
          return;
        }
        const pick = pickGround(pointCloud, renderer, camera, ray);
        if (!pick.confident) {
          useToolStore.getState().setPickError("无法确定落点,请在点云密集处重试");
          return;
        }
        useToolStore.getState().startDraft({
          featureId: crypto.randomUUID(),
          position: pick.position,
        });
        return;
      }

      const raycaster = new Raycaster();
      raycaster.set(ray.origin, ray.direction);
      const hits = raycaster.intersectObjects(markerGroup.children, true);
      const hitFeatureId = hits.length > 0 ? findFeatureId(hits[0]!.object) : null;
      useToolStore.getState().selectFeature(hitFeatureId);
    }
    renderer.domElement.addEventListener("click", handleClick);

    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();
      const pointCloud = pointCloudRef.current;
      if (pointCloud) {
        potree.updatePointClouds([pointCloud], camera, renderer);
        setProgress(pointCloud.progress);
      }
      renderer.render(scene, camera);
    }
    animate();

    function handleResize() {
      camera.aspect = el.clientWidth / el.clientHeight;
      camera.updateProjectionMatrix();
      renderer.setSize(el.clientWidth, el.clientHeight);
    }
    window.addEventListener("resize", handleResize);

    return () => {
      disposed = true;
      cancelAnimationFrame(frameId);
      window.removeEventListener("resize", handleResize);
      window.removeEventListener("keydown", handleKeyDown);
      renderer.domElement.removeEventListener("click", handleClick);
      controls.dispose();
      renderer.dispose();
      el.removeChild(renderer.domElement);
    };
  }, [manifest]);

  const features = useRevisionStore(selectEffectiveFeatures);
  const selectedFeatureId = useToolStore((state) => state.selectedFeatureId);

  useEffect(() => {
    const group = markerGroupRef.current;
    if (!group) {
      return;
    }
    group.clear();
    for (const feature of features) {
      if (feature.featureType !== "WAYPOINT") {
        continue;
      }
      group.add(buildWaypointMarker(feature, feature.id === selectedFeatureId));
    }
  }, [features, selectedFeatureId]);

  return (
    <div
      ref={containerRef}
      data-testid="scene-canvas"
      data-point-cloud-progress={progress}
      style={{ width: "100%", height: "100%" }}
    >
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
```

- [ ] **Step 2: 修改 `StatusBar.tsx`,加载进度改用点云百分比取代"区块加载:N/M"**

用以下内容整体替换该文件:

```tsx
interface StatusBarProps {
  waypointCount: number;
  pointCloudProgress: number;
}

/**
 * 底部状态条:点云加载进度 + 当前草稿下的 WAYPOINT 计数。M0-6 之前的"区块加载:
 * N/M"假设点云是"总共 N 个离散 chunk、加载完就是 100%"的模型,流式八叉树不满足
 * 这个前提(节点是按相机位置持续动态加载/卸载的开放集合,没有固定的"总数"),
 * 所以换成 PointCloudOctree.progress(库自带的 0-1 进度 getter)。
 */
export function StatusBar({ waypointCount, pointCloudProgress }: StatusBarProps) {
  const percent = Math.round(pointCloudProgress * 100);

  return (
    <footer data-testid="status-bar">
      <span>点云加载:{percent}%</span>
      <span>任务点:{waypointCount}</span>
    </footer>
  );
}
```

- [ ] **Step 3: 更新 `StatusBar.test.tsx`**

用以下内容整体替换该文件:

```typescript
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StatusBar } from "./StatusBar.js";

describe("StatusBar", () => {
  afterEach(() => {
    cleanup();
  });

  it("shows point cloud loading progress as a percentage", () => {
    render(<StatusBar waypointCount={0} pointCloudProgress={0.42} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("点云加载:42%");
  });

  it("shows 0% before any progress has been reported", () => {
    render(<StatusBar waypointCount={0} pointCloudProgress={0} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("点云加载:0%");
  });

  it("shows 100% once fully loaded", () => {
    render(<StatusBar waypointCount={0} pointCloudProgress={1} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("点云加载:100%");
  });

  it("shows the waypoint count", () => {
    render(<StatusBar waypointCount={3} pointCloudProgress={1} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("任务点:3");
  });
});
```

- [ ] **Step 4: 修改 `App.tsx`,把 `StatusBar` 的调用点从旧 props 改成新 props**

找到 `App.tsx` 里渲染 `<StatusBar waypointCount={waypointCount} />` 的地方(具体代码需要读取当前文件确认上下文,因为 M1-3a 之后 `App.tsx` 已经过多次修改),改为传入新增的 `pointCloudProgress` prop。由于 `SceneCanvas` 内部把加载进度写在了 DOM 的 `data-point-cloud-progress` 属性上(供 e2e 断言用),`App.tsx` 本身不需要单独订阅进度状态——**这一步需要先读取 `App.tsx` 当前完整内容,再决定具体怎么把 `SceneCanvas` 内部的 `progress` 状态"抬升"到 `App.tsx` 层供 `StatusBar` 使用**。推荐做法:给 `SceneCanvas` 增加一个可选的 `onProgressChange?: (progress: number) => void` 回调 prop,在其 `animate()` 循环里 `setProgress` 的同时调用它;`App.tsx` 用 `useState` 接住这个值再传给 `StatusBar`。具体改法:

在 `SceneCanvas.tsx` 里,`SceneCanvasProps` 增加:
```tsx
interface SceneCanvasProps {
  manifest: PointCloudManifest;
  onProgressChange?: (progress: number) => void;
}
```
`animate()` 函数体内 `setProgress(pointCloud.progress);` 那一行之后追加:
```tsx
        onProgressChange?.(pointCloud.progress);
```
(注意 `onProgressChange` 需要通过 `useEffect` 的依赖或 ref 方式拿到最新引用,避免闭包捕获旧值——最简单做法是在 `useEffect` 的依赖数组里不加 `onProgressChange` 本身,而是用一个 `useRef` 存最新回调:
```tsx
  const onProgressChangeRef = useRef(onProgressChange);
  onProgressChangeRef.current = onProgressChange;
```
在 `animate()` 里调用 `onProgressChangeRef.current?.(pointCloud.progress);`,`useEffect` 依赖数组保持 `[manifest]` 不变,不因为父组件每次渲染传入新的函数引用就重建整个场景。)

`App.tsx` 里:
```tsx
  const [pointCloudProgress, setPointCloudProgress] = useState(0);
  // ...
  <SceneCanvas manifest={manifest} onProgressChange={setPointCloudProgress} />
  // ...
  <StatusBar waypointCount={waypointCount} pointCloudProgress={pointCloudProgress} />
```

- [ ] **Step 5: 运行前端全量测试**

Run: `pnpm --filter studio-web run test`
Expected: 全部通过,无回归。

- [ ] **Step 6: 运行 typecheck + lint,确认 Task 1 删除 `ChunkManifest`/`ChunkDescriptor` 之后全仓库真正编译通过(这是从 Task 1 结尾就处于"中间破损状态"以来第一次要求全绿)**

Run: `pnpm run bootstrap`
Expected: 退出码 0(install/generate/typecheck/lint 四段全过)。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/scene-renderer/SceneCanvas.tsx \
  apps/studio-web/src/scene-renderer/StatusBar.tsx \
  apps/studio-web/src/scene-renderer/StatusBar.test.tsx \
  apps/studio-web/src/App.tsx
git commit -m "feat(studio-web): SceneCanvas 接入流式加载器,恢复 LOD 剔除,StatusBar 进度指标改造"
```

---

### Task 9: 人工验证 runbook + `implementation-status.md` 更新

**Files:**
- Create: `docs/runbooks/m0-6-pointcloud-lod-validation.md`
- Modify: `docs/implementation-status.md`

**Interfaces:**
- 无代码接口——这是文档产出任务,记录真实千万级点云的转换耗时/产物体积/浏览器渲染表现,供后续任何人复现验证或核对当前状态。

**这个任务不是自动化测试**——按设计规格的测试计划,真实千万级点云验证必须人工执行(产物文件几百 MB~几个 GB,不适合进 git/CI)。以下步骤本身要被**协调者亲自执行一遍**并把实测结果填进 runbook(不是只写步骤不跑),仿照 M0-5 的先例。

- [ ] **Step 1: 创建 runbook 文档骨架**

```markdown
# M0-6 人工验证 Runbook:千万级点云转换与渲染

## 目的

验证 PDAL+PotreeConverter 转换管线与 `@pnext/three-loader` 原生流式加载器能不能
真正撑住千万级真实园区/校园级 LiDAR 点云,记录实际转换耗时、产物体积、浏览器
渲染表现。这是 M0-6 设计规格里"自动化测试证明不了,必须真机验证"的那部分。

## 前置条件

- `pnpm run demo:m0` 或等价方式启动全栈(postgres/minio/studio-api/asset-worker),
  确认 asset-worker 镜像已经按 Task 5 的 Dockerfile 重新构建
  (`docker compose up -d --build asset-worker`)。
- studio-web dev server 已启动。

## Step 1: 下载真实数据集

1. 打开 https://portal.opentopography.org/dataCatalog
2. 选择一个公共领域/CC BY 许可的机载 LiDAR 数据集(设计规格调研阶段确认过
   Utah/Oregon 等州级数据集满足许可要求)。
3. 用平台的在线裁剪工具框选一个约 1km×1km 的区域(对应约 800 万~2000 万点,
   取决于该数据集的点密度)。
4. 下载为 LAS 格式。

**实测记录**(执行时填写):
- 数据集名称:___
- 许可证:___
- 裁剪区域大小:___
- 下载文件大小:___
- 实际点数(用 `pdal info --summary downloaded.las` 查看):___

## Step 2: 转成 PCD 供上传(因为现有资产登记流程走的是 PCD 上传路径)

```bash
pdal translate downloaded.las downloaded.pcd
```

**实测记录**:
- 转换耗时:___
- 输出 PCD 文件大小:___

## Step 3: 通过现有资产登记 + asset-worker 处理链路跑一遍

参照 `apps/studio-web/scripts/register-fixture.ts` 或 `scripts/seedDemoFixture.ts`
的模式(计算 sha256、建项目/会话、上传 MinIO、调用
`POST /internal/process-asset`),用 Step 2 产出的 PCD 文件替换掉现有的小型
demo fixture。

**实测记录**:
- PDAL(PCD→LAS)转换耗时:___
- PotreeConverter 转换耗时:___
- 转换过程峰值内存占用(`docker stats asset-worker` 观察):___
- 产物 `metadata.json`/`octree.bin`/`hierarchy.bin` 各自大小:___
- 是否触发过内存不足/进程崩溃:___(如果触发,记录具体报错,并评估是否需要引入
  `lastile` 预分块缓解——见设计规格"不做"部分的说明,这不是本里程碑的强制要求)

## Step 4: 浏览器里验证渲染表现

1. 打开对应会话的 viewer URL。
2. 观察点云是否正确渲染(不是黑屏/白屏/只有部分区域有点)。
3. 平移、缩放、旋转相机,观察是否流畅(主观评估:是否有明显卡顿/掉帧)。
4. 打开浏览器开发者工具的 Performance/Memory 面板,观察内存占用是否随着平移/
   缩放持续增长不回落(内存泄漏迹象)还是保持在合理范围内(说明 LOD 卸载在
   正常工作)。
5. 按 Home 键回到初始视角,确认相机能正确框住整个点云范围(验证
   `manifest.boundingBox` 取景逻辑生效)。
6. 打开浏览器开发者工具的 Network 面板,过滤出对 `octree.bin`/`hierarchy.bin`
   的请求,平移缩放几次触发更多节点加载,观察:请求 URL 是否始终只有这两个固定
   文件(不会看到额外的 `r0.bin`/`r01.bin` 之类按节点单独命名的文件);请求头是否
   带 `Range`(确认走的是同一文件内部分段取字节,不是整文件下载)。这一步是为了
   验证设计规格"关键技术依据"第 4 条(Potree 2.0 格式固定 3 文件、按 Range 分段)
   ——规格里明确写明这是"设计阶段基于类型声明的推断,需要用真实转换产物 + 真实
   网络请求日志验证",这一步就是那次验证。

**实测记录**:
- 首次可见点云的时间(从打开页面到看到第一批点):___
- 平移/缩放主观流畅度:___
- 内存占用观察(初始 / 平移缩放几分钟后 / 是否随时间增长):___
- 是否有渲染异常(黑屏、点云错位、marker 消失等):___
- Network 面板观察:是否只请求 `octree.bin`/`hierarchy.bin`/`metadata.json` 三个
  文件、是否带 `Range` 头、是否符合"3 文件 + Range 分段"的假设:___(如果不符合,
  记录实际观察到的请求模式,评估是否需要调整 `PointCloudManifest.potree` 的字段
  形状——这属于设计假设被证伪的情况,需要回头修改 Task 1 的契约设计,不是简单的
  bug 修复)

## 结论

(执行完成后填写:这套管线能否支撑目标规模,有没有发现需要在后续里程碑处理的
瓶颈,比如是否需要引入 `lastile` 预分块、是否需要调整默认采样策略等。)
```

- [ ] **Step 2: 协调者实际执行上述 Step 1-4,把每一处"实测记录"填上真实数据**

这一步没有固定的 bash 命令可以照抄——需要真的去 OpenTopography 下载数据、真的跑一遍转换、真的在浏览器里操作观察。执行完成后,把结果补全进 `docs/runbooks/m0-6-pointcloud-lod-validation.md` 文件,不要留占位符。

- [ ] **Step 3: 更新 `docs/implementation-status.md`**

在里程碑总览表格里找到之前 M1-3a 收尾时写的这一行:
```
| M1-3 子阶段 B/C、M1-4 | CHANNEL/ZONE/DOCK/FACILITY 工具、关系连接、锁冲突/断网健壮性收尾 | 🔒 锁定(子阶段 A 完成后启动) |
```

在这一行**之前**插入新的一行:
```
| M0-6 | 点云流式 LOD(千万级点云支持) | ✅ 完成(PDAL+PotreeConverter 转换管线、@pnext/three-loader 原生流式加载,人工验证见 docs/runbooks/m0-6-pointcloud-lod-validation.md) |
```

在文件里找一个合适的位置(比如 M0-5 章节之后、M1-1 章节之前,保持时间顺序)新增一个 `## M0-6:点云流式 LOD(千万级点云支持)` 章节,内容包括:提交范围(commit hash 区间,执行完 Task 1-9 之后填)、产出物清单(参照本计划的文件结构总览)、测试结果(各 Task 的自动化测试通过情况汇总 + Step 2 人工验证的关键结论)、Deferred 项(如果 Step 2 发现了需要后续处理的问题,比如内存优化,记在这里而不是丢在对话记录里)、交接契约(`PointCloudManifest.boundingBox`/`potree.*` 三个字段的稳定性、后续里程碑如果要引入更多点云相关能力时的复用点)。

- [ ] **Step 4: Commit**

```bash
git add docs/runbooks/m0-6-pointcloud-lod-validation.md docs/implementation-status.md
git commit -m "docs: M0-6 点云流式 LOD 人工验证 runbook 与里程碑记录"
```
