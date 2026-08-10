# M0-4: Web 前端只读 3D 点云/轨迹浏览器 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 新建 `apps/studio-web`(Vite + React + TypeScript 严格模式),让地图工程师能用合法 JWT 打开一个已登记点云资产的会话,看到点云与轨迹在同一三维坐标系下正确叠加;无 token/错误角色无法看到内容。

**Architecture:** `session-shell` 负责会话引入与鉴权门控;`api-client` 封装 REST 调用与错误映射;`point-cloud-runtime` 把 M0-3 的扁平 `ChunkManifest` 转换为可喂给 `@pnext/three-loader` 的内存态单层八叉树对象(不走该库的文件解析层);`scene-renderer` 用 Three.js 承载点云、轨迹、相机与状态条。四个模块严格按 `CLAUDE.md` 前端模块边界表分工,互不越界。

**Tech Stack:** React 19、TypeScript 严格模式、Vite、TanStack Query(服务端数据)、Zustand(客户端状态)、Three.js `~0.160.0`、`@pnext/three-loader@1.0.0`(Potree 八叉树节点类,内存构建,不走其文件加载器)、Vitest + Testing Library(单元/组件测试,jsdom 环境)、Playwright(e2e 与浏览器态验证)。

## Global Constraints

- 点云保持只读:浏览器不得整文件下载原始 PCD,只通过 manifest 的短时预签名 chunk URL 拉取分块二进制。
- 不做编辑锁、草稿保存、通道/区域/任务点/设施线绘制工具、属性表单、质量问题叠加——均为 M1 及以后。
- 不做 2D/俯视图独立编辑模式;正交投影仅是同一 3D 场景的相机参数切换。
- 不接 WebSocket;`GET .../point-cloud/manifest` 的 `409 MANIFEST_NOT_READY` 用指数退避轮询处理,不是错误态。
- 不静默失败:401/403/404/网络错误等一律映射为明确的、非 2xx 语义的 UI 阻塞态或可见提示,不吞异常。
- 会话 token 只存于内存(React 组件状态,从解析出的 URL 一路作为 props 往下传),不得写入 `localStorage`/`sessionStorage`。
- `@pnext/three-loader` 的 `Potree.loadPointCloud(url, ...)` 走 `cloud.js` 文件解析,本计划不使用该入口;改为直接构造该库导出的 `PointCloudOctreeGeometry`/`PointCloudOctreeGeometryNode`/`PointCloudOctree` 类,在内存中手工搭建单层八叉树。`BinaryLoader` 类不在包的公开导出中,用鸭子类型占位对象代替(字段:`version`/`boundingBox`/`scale`/`xhrRequest`/`dispose()`/`load()`,`load()` 主动抛错以便在测试里捕获意外调用)。
- `@pnext/three-loader` 的 peer dependency 是 `three@~0.160.0`(不是仓库外其他项目可能用的最新版 three.js),`@types/three` 同步锁定 `~0.160.0`。
- `@pnext/three-loader@1.0.0` 的 `package.json` 声明 `engines.node: >=22.21.1`,高于仓库根 `.nvmrc`/`package.json` 的 Node 20 基线。仓库未配置 `engine-strict`,`pnpm install` 只会打印警告、不会失败。**不要**因为这条警告去升级仓库整体 Node 版本或降级到该库的旧版本——这是已知且可接受的偏差,仅影响本地安装时的 engines 检查,不影响该库编译到浏览器后的实际运行(它只在浏览器里跑,Node 版本对其运行时行为无关)。
- 会话入口约定:`/session/{sessionId}?token=...`,不引入路由库(`react-router-dom` 等),用原生 `URL`/`URLSearchParams` 解析。
- 全部新代码遵循仓库 TypeScript 严格模式约定(`@typescript-eslint/no-explicit-any: error`),禁止 `any`。

---

## 文件结构总览

```text
apps/studio-web/
├── package.json
├── tsconfig.json                          # solution 文件,只有 references
├── tsconfig.app.json                      # src/** 的实际配置(DOM lib)
├── tsconfig.node.json                     # vite/vitest/playwright 配置文件的类型检查(Node lib)
├── vite.config.ts
├── vitest.config.ts
├── playwright.config.ts
├── index.html
├── src/
│   ├── main.tsx
│   ├── App.tsx                            # 顶层会话页拼装(Task 9 替换 Task 1 的最小版本)
│   ├── App.test.tsx
│   ├── api-client/
│   │   ├── errors.ts                      # ApiClientError + ErrorCode→用户提示映射
│   │   ├── client.ts                      # fetch 封装、鉴权头、错误映射
│   │   └── client.test.ts
│   ├── session-shell/
│   │   ├── parseSessionUrl.ts             # /session/{id}?token=... → {sessionId, token}
│   │   ├── parseSessionUrl.test.ts
│   │   ├── useSession.ts                  # TanStack Query:GET /map-sessions/{id}
│   │   ├── useManifest.ts                 # TanStack Query:GET manifest,409 退避轮询
│   │   ├── SessionShell.tsx               # 鉴权门控,承载子组件(不含顶部栏)
│   │   ├── SessionShell.test.tsx
│   │   ├── SessionTopBar.tsx
│   │   └── SessionTopBar.test.tsx
│   ├── point-cloud-runtime/
│   │   ├── chunkLoader.ts                 # 逐 chunk 拉取二进制,per-chunk 重试退避
│   │   ├── chunkLoader.test.ts
│   │   ├── loadingStatsStore.ts           # Zustand:每个 chunk 的加载状态
│   │   ├── octreeAdapter.ts               # 纯函数:ChunkManifest → 单层八叉树构建计划
│   │   ├── octreeAdapter.test.ts
│   │   ├── buildPointCloudOctree.ts       # 内存构建 PointCloudOctreeGeometry/PointCloudOctree
│   │   ├── buildPointCloudOctree.test.ts
│   │   ├── loadPointCloudOctree.ts        # manifest → 拉取全部 chunk → 构建 PointCloudOctree
│   │   └── loadPointCloudOctree.test.ts
│   └── scene-renderer/
│       ├── SceneCanvas.tsx                # Three.js 场景/相机/渲染循环,挂载点云与轨迹
│       ├── cameraControls.ts              # 复位/聚焦轨迹取景计算
│       ├── cameraControls.test.ts
│       ├── TrajectoryLine.ts              # TrajectoryKeyframe[] → THREE.Line
│       ├── TrajectoryLine.test.ts
│       └── StatusBar.tsx
├── test/
│   └── setup.ts
└── e2e/
    ├── spike/
    │   ├── index.html                     # Task 2:内存八叉树浏览器验证入口
    │   └── main.ts
    ├── potree-spike.spec.ts               # Task 2:真实浏览器验证内存八叉树构造
    ├── fixtures/
    │   ├── generate-multi-chunk-cloud.mjs # 程序化生成跨 4 个网格 chunk 的合成点云 + 轨迹
    │   ├── multi-chunk-cloud.pcd          # 生成器的确定性输出,已提交
    │   └── multi-chunk-trajectory.json    # 生成器的确定性输出,已提交
    ├── registerFixture.ts                 # 调用 gateway + asset-worker 注册 fixture 资产
    └── session-viewer.spec.ts             # Task 11:完整会话流程 e2e
```

---

### Task 1: 项目骨架(Vite + React + TS + ESLint + Vitest + Playwright)

**Files:**
- Create: `apps/studio-web/package.json`
- Create: `apps/studio-web/tsconfig.json`
- Create: `apps/studio-web/tsconfig.app.json`
- Create: `apps/studio-web/tsconfig.node.json`
- Create: `apps/studio-web/vite.config.ts`
- Create: `apps/studio-web/vitest.config.ts`
- Create: `apps/studio-web/playwright.config.ts`
- Create: `apps/studio-web/index.html`
- Create: `apps/studio-web/src/main.tsx`
- Create: `apps/studio-web/src/App.tsx`
- Create: `apps/studio-web/test/setup.ts`
- Modify: `eslint.config.mjs`(根目录,新增 studio-web 专属的 React 规则块)
- Modify: `.gitignore`(新增 Playwright 产物目录)

**Interfaces:**
- Consumes: 无(全新包)
- Produces: 可通过 `pnpm --filter studio-web run dev` 启动的最小 React 应用;`pnpm run bootstrap`(仓库根)在纳入 studio-web 后仍然全绿;是后续全部任务的运行基座。

- [ ] **Step 1: 创建 `apps/studio-web/package.json`**

```json
{
  "name": "studio-web",
  "version": "0.0.0",
  "private": true,
  "type": "module",
  "scripts": {
    "dev": "vite",
    "build": "tsc -b && vite build",
    "preview": "vite preview",
    "test": "vitest run",
    "typecheck": "tsc -b",
    "e2e": "playwright test"
  },
  "dependencies": {
    "@hdmap/contracts": "workspace:*",
    "@pnext/three-loader": "1.0.0",
    "@tanstack/react-query": "^5.101.4",
    "react": "^19.2.8",
    "react-dom": "^19.2.8",
    "three": "~0.160.0",
    "zustand": "^5.0.14"
  },
  "devDependencies": {
    "@playwright/test": "^1.62.1",
    "@testing-library/jest-dom": "^7.0.0",
    "@testing-library/react": "^16.3.2",
    "@types/react": "^19.2.18",
    "@types/react-dom": "^19.2.4",
    "@types/three": "~0.160.0",
    "@vitejs/plugin-react": "^6.0.5",
    "eslint-plugin-react-hooks": "^7.1.1",
    "eslint-plugin-react-refresh": "^0.5.3",
    "jsdom": "^30.0.1",
    "typescript": "^5.5.4",
    "vite": "^8.2.1",
    "vitest": "^4.1.10"
  }
}
```

- [ ] **Step 2: 创建 `apps/studio-web/tsconfig.json`(solution 文件)**

```json
{
  "files": [],
  "references": [
    { "path": "./tsconfig.app.json" },
    { "path": "./tsconfig.node.json" }
  ]
}
```

- [ ] **Step 3: 创建 `apps/studio-web/tsconfig.app.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "useDefineForClassFields": true,
    "lib": ["ES2022", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "Bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "moduleDetection": "force",
    "noEmit": true,
    "jsx": "react-jsx",
    "strict": true,
    "noUnusedLocals": true,
    "noUnusedParameters": true,
    "noFallthroughCasesInSwitch": true,
    "composite": true,
    "tsBuildInfoFile": "./node_modules/.tmp/tsconfig.app.tsbuildinfo"
  },
  "include": ["src", "test"]
}
```

- [ ] **Step 4: 创建 `apps/studio-web/tsconfig.node.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "lib": ["ES2023"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "Bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "moduleDetection": "force",
    "noEmit": true,
    "strict": true,
    "composite": true,
    "tsBuildInfoFile": "./node_modules/.tmp/tsconfig.node.tsbuildinfo"
  },
  "include": ["vite.config.ts", "vitest.config.ts", "playwright.config.ts"]
}
```

- [ ] **Step 5: 创建 `apps/studio-web/vite.config.ts`**

```typescript
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// studio-web:只读 3D 点云/轨迹浏览器。
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
  },
});
```

- [ ] **Step 6: 创建 `apps/studio-web/vitest.config.ts`**

```typescript
import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  test: {
    environment: "jsdom",
    setupFiles: ["./test/setup.ts"],
    include: ["src/**/*.test.{ts,tsx}"],
  },
});
```

- [ ] **Step 7: 创建 `apps/studio-web/test/setup.ts`**

```typescript
import "@testing-library/jest-dom/vitest";
```

- [ ] **Step 8: 创建 `apps/studio-web/playwright.config.ts`**

```typescript
import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: "./e2e",
  fullyParallel: false,
  retries: 0,
  reporter: "list",
  use: {
    baseURL: "http://localhost:5173",
    trace: "retain-on-failure",
  },
  webServer: {
    command: "pnpm run dev",
    url: "http://localhost:5173",
    reuseExistingServer: !process.env.CI,
    timeout: 30_000,
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
});
```

- [ ] **Step 9: 创建 `apps/studio-web/index.html`**

```html
<!doctype html>
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Web HD Map Studio</title>
  </head>
  <body>
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
```

- [ ] **Step 10: 创建 `apps/studio-web/src/App.tsx`(最小版本,Task 9 会替换为完整内容)**

```tsx
function App() {
  return <div>Web HD Map Studio</div>;
}

export default App;
```

- [ ] **Step 11: 创建 `apps/studio-web/src/main.tsx`**

```tsx
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import App from "./App.js";

const rootElement = document.getElementById("root");
if (!rootElement) {
  throw new Error("#root 挂载点不存在");
}

createRoot(rootElement).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
```

- [ ] **Step 12: 修改根 `eslint.config.mjs`,新增 studio-web 的 React 规则块**

在文件末尾的 `);` 之前追加两个数组元素(注意 `files` 字段放在 spread 之后,防止被插件自带的 `files` 覆盖):

```javascript
import js from "@eslint/js";
import tseslint from "typescript-eslint";
import reactHooks from "eslint-plugin-react-hooks";
import { reactRefresh } from "eslint-plugin-react-refresh";

export default tseslint.config(
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    ignores: [
      "**/dist/**",
      "**/node_modules/**",
      "**/generated/**",
      "**/target/**",
    ],
  },
  {
    rules: {
      "@typescript-eslint/no-unused-vars": [
        "error",
        { argsIgnorePattern: "^_" },
      ],
      "@typescript-eslint/no-explicit-any": "error",
    },
  },
  {
    ...reactHooks.configs.flat.recommended,
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
  {
    ...reactRefresh.configs.vite(),
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
);
```

- [ ] **Step 13: 修改根 `.gitignore`,新增 Playwright 产物目录**

在文件末尾追加:

```gitignore

# Playwright 测试产物
apps/*/test-results/
apps/*/playwright-report/
apps/*/blob-report/
apps/*/playwright/.cache/
```

- [ ] **Step 14: 安装依赖**

Run: `pnpm install`
Expected: 成功安装,`pnpm-lock.yaml` 更新。安装过程可能对 `@pnext/three-loader` 打印 `engines.node` 版本警告(要求 `>=22.21.1`)——这是已知、可接受的警告(见 Global Constraints),不要尝试通过升级仓库 Node 版本或更换依赖版本来消除它。

- [ ] **Step 15: 验证类型检查与 lint**

Run: `pnpm --filter studio-web run typecheck`
Expected: 无错误退出。

Run: `pnpm run lint`(仓库根,校验 studio-web 是否被正确纳入且规则生效)
Expected: 无错误退出。

- [ ] **Step 16: 验证开发服务器能启动**

Run: `pnpm --filter studio-web run dev &`(后台启动),等待启动后 `curl -sf http://localhost:5173/` 或用浏览器访问
Expected: 页面加载,显示"Web HD Map Studio"文字,浏览器控制台无报错。随后停止进程。

- [ ] **Step 17: 验证仓库根 bootstrap 仍然全绿**

Run: `pnpm run bootstrap`
Expected: 退出码 0(install → generate → typecheck → lint 四段全过,含 studio-web)。

- [ ] **Step 18: Commit**

```bash
git add apps/studio-web eslint.config.mjs .gitignore pnpm-lock.yaml
git commit -m "chore(studio-web): 初始化 Vite + React + TS 项目骨架"
```

---

### Task 2: point-cloud-runtime —— 内存构建八叉树节点(核心技术验证 + 可复用实现)

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.test.ts`
- Create: `apps/studio-web/e2e/spike/index.html`
- Create: `apps/studio-web/e2e/spike/main.ts`
- Create: `apps/studio-web/e2e/potree-spike.spec.ts`

**Interfaces:**
- Consumes: `@pnext/three-loader` 导出的 `Potree`/`PointCloudOctree`/`PointCloudOctreeGeometry`/`PointCloudOctreeGeometryNode`;`three` 的 `Box3`/`BufferGeometry`/`Float32BufferAttribute`
- Produces: `buildOctreeGeometry(rootBoundingBox, leaves): PointCloudOctreeGeometry`(纯几何构造,jsdom 可测)与 `buildPointCloudOctree(rootBoundingBox, leaves): PointCloudOctree`(含材质初始化,只能在真实浏览器验证)——这是 Task 7 的直接依赖:Task 7 的 `octreeAdapter.ts` 产出 `rootBoundingBox` + `leaves` 描述,交给本任务的 `buildPointCloudOctree` 构造真正的 Three.js 场景对象。

Global Constraints 中已写明的技术前提(不重复验证,直接应用):`BinaryLoader` 不在包公开导出中,用鸭子类型占位对象代替;`PointCloudOctree` 构造需要真实 Canvas 2D 上下文,jsdom 验证不了。

- [ ] **Step 1: 写失败测试(RED)—— `buildOctreeGeometry` 的 Vitest 单元测试**

创建 `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.test.ts`:

```typescript
import { Box3, Vector3 } from "three";
import { describe, expect, it, vi } from "vitest";
import { buildOctreeGeometry } from "./buildPointCloudOctree.js";

describe("buildOctreeGeometry", () => {
  it("builds a root node with one child leaf per input, geometry pre-populated and marked loaded", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const leafBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(5, 5, 5));
    const positions = new Float32Array([0, 0, 0, 1, 1, 1, 2, 2, 2]);

    const pcoGeometry = buildOctreeGeometry(rootBoundingBox, [
      { id: "chunk-0-0", boundingBox: leafBoundingBox, positions },
    ]);

    expect(pcoGeometry.root.loaded).toBe(true);
    expect(pcoGeometry.root.children).toHaveLength(1);

    const child = pcoGeometry.nodes["chunk-0-0"];
    expect(child).toBeDefined();
    expect(child?.loaded).toBe(true);
    expect(child?.numPoints).toBe(3);
    expect(child?.geometry?.getAttribute("position").count).toBe(3);
  });

  it("throws when given an empty leaves array", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(1, 1, 1));
    expect(() => buildOctreeGeometry(rootBoundingBox, [])).toThrow(/不能为空/);
  });

  it("never invokes the underlying loader's network/load hooks during construction", () => {
    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(1, 1, 1));
    const positions = new Float32Array([0, 0, 0]);

    // 构造过程中不应有任何异常抛出——loaderStub 的 xhrRequest/load 一旦被调用就会
    // 主动 throw,所以"整个构造流程不抛异常"就是"从未触发网络加载"的证明。
    expect(() =>
      buildOctreeGeometry(rootBoundingBox, [
        { id: "leaf", boundingBox: rootBoundingBox.clone(), positions },
      ]),
    ).not.toThrow();
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- buildPointCloudOctree`
Expected: FAIL(`buildPointCloudOctree.ts` 不存在或未导出 `buildOctreeGeometry`)。

- [ ] **Step 3: 实现 `apps/studio-web/src/point-cloud-runtime/buildPointCloudOctree.ts`(GREEN)**

```typescript
import { Box3, BufferGeometry, Float32BufferAttribute } from "three";
import {
  Potree,
  PointCloudOctree,
  PointCloudOctreeGeometry,
  PointCloudOctreeGeometryNode,
} from "@pnext/three-loader";

/** 单个八叉树叶子节点的输入描述:一个 chunk 的包围盒与已加载到内存的坐标数据。 */
export interface OctreeLeafInput {
  id: string;
  boundingBox: Box3;
  /** x,y,z 交错排列的坐标,与 M0-3 chunk 二进制格式一致。 */
  positions: Float32Array;
}

interface LoaderStub {
  version: string;
  boundingBox: Box3;
  scale: number;
  xhrRequest: () => Promise<Response>;
  dispose: () => void;
  load: () => Promise<void>;
}

/**
 * 手工搭建一棵单层八叉树几何结构(PointCloudOctreeGeometry + 若干叶子节点)。
 *
 * @pnext/three-loader 的公开入口 Potree.loadPointCloud() 走 cloud.js 文件解析,
 * 本函数完全绕开该文件格式:直接构造库导出的公开几何/节点类,每个叶子节点的
 * geometry 直接赋值为我们自己从 Float32Array 构建的 BufferGeometry 并标记为
 * 已加载,从而不触发该库的网络加载层。
 *
 * BinaryLoader 类不在包的公开导出中(仅类型声明可见,运行时打包产物不导出),
 * 用鸭子类型占位对象代替——编译后的 JS 没有运行时类型检查,占位对象只要具备
 * 构造函数实际读取的字段即可。占位对象的 xhrRequest/load 主动抛错,一旦真的
 * 被调用会让调用方立刻发现异常,而不是静默发出网络请求。
 */
export function buildOctreeGeometry(
  rootBoundingBox: Box3,
  leaves: OctreeLeafInput[],
): PointCloudOctreeGeometry {
  if (leaves.length === 0) {
    throw new Error("buildOctreeGeometry: leaves 不能为空数组");
  }

  const loaderStub = createLoaderStub(rootBoundingBox);
  const pcoGeometry = new PointCloudOctreeGeometry(
    loaderStub as unknown as ConstructorParameters<typeof PointCloudOctreeGeometry>[0],
    rootBoundingBox,
    rootBoundingBox.clone(),
    rootBoundingBox.min.clone(),
    loaderStub.xhrRequest,
  );

  const rootNode = new PointCloudOctreeGeometryNode("r", pcoGeometry, rootBoundingBox);
  rootNode.loaded = true;
  rootNode.numPoints = 0;
  rootNode.geometry = new BufferGeometry();
  pcoGeometry.root = rootNode;
  pcoGeometry.nodes["r"] = rootNode;

  for (const leaf of leaves) {
    const childNode = new PointCloudOctreeGeometryNode(leaf.id, pcoGeometry, leaf.boundingBox);
    childNode.loaded = true;
    childNode.numPoints = leaf.positions.length / 3;
    childNode.geometry = buildLeafGeometry(leaf.positions);
    childNode.parent = rootNode;
    rootNode.addChild(childNode);
    pcoGeometry.nodes[leaf.id] = childNode;
  }

  return pcoGeometry;
}

/**
 * 在 buildOctreeGeometry 基础上包一层 PointCloudOctree(Three.js Object3D)。
 *
 * PointCloudOctree 的构造函数会初始化材质并生成渐变/分类查找纹理,需要真实的
 * Canvas 2D 上下文——jsdom 环境下 getContext() 返回 null 会导致构造失败,这部分
 * 只能在真实浏览器(见 e2e/potree-spike.spec.ts)验证,不写 Vitest 用例。
 */
export function buildPointCloudOctree(
  rootBoundingBox: Box3,
  leaves: OctreeLeafInput[],
): PointCloudOctree {
  const pcoGeometry = buildOctreeGeometry(rootBoundingBox, leaves);
  const potree = new Potree();
  return new PointCloudOctree(potree, pcoGeometry);
}

function buildLeafGeometry(positions: Float32Array): BufferGeometry {
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));
  return geometry;
}

function createLoaderStub(boundingBox: Box3): LoaderStub {
  return {
    version: "1.8",
    boundingBox,
    scale: 0.001,
    xhrRequest: () => {
      throw new Error(
        "buildOctreeGeometry: 不应触发网络请求(所有节点应已预加载 geometry)",
      );
    },
    dispose: () => {},
    load: () => {
      throw new Error(
        "buildOctreeGeometry: loaderStub.load() 不应被调用(节点已标记 loaded)",
      );
    },
  };
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- buildPointCloudOctree`
Expected: PASS(3 个用例)。

- [ ] **Step 5: 创建浏览器验证入口 `apps/studio-web/e2e/spike/index.html`**

```html
<!doctype html>
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
    <title>Potree spike</title>
  </head>
  <body>
    <canvas id="spike-canvas" width="400" height="300"></canvas>
    <script type="module" src="./main.ts"></script>
  </body>
</html>
```

- [ ] **Step 6: 创建 `apps/studio-web/e2e/spike/main.ts`**

```typescript
import { Box3, PerspectiveCamera, Scene, Vector3, WebGLRenderer } from "three";
import { buildPointCloudOctree } from "../../src/point-cloud-runtime/buildPointCloudOctree.js";

declare global {
  interface Window {
    __spikeResult?: {
      constructed: boolean;
      numVisiblePoints: number;
      error: string | null;
    };
  }
}

async function run() {
  try {
    const canvas = document.getElementById("spike-canvas") as HTMLCanvasElement;
    const renderer = new WebGLRenderer({ canvas });
    renderer.setSize(400, 300);

    const scene = new Scene();
    const camera = new PerspectiveCamera(60, 400 / 300, 0.1, 1000);
    camera.position.set(5, 5, 20);
    camera.lookAt(5, 5, 5);

    const rootBoundingBox = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const positions = new Float32Array([1, 1, 1, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5, 5, 5]);
    const pco = buildPointCloudOctree(rootBoundingBox, [
      { id: "chunk-0-0", boundingBox: rootBoundingBox.clone(), positions },
    ]);
    pco.material.size = 2.0;
    scene.add(pco);

    // 引入方式与 @pnext/three-loader README 一致:每帧调用 updatePointClouds
    // 驱动视锥剔除/可见性调度,这里只需要跑一次即可验证不抛异常、不触发网络请求。
    const { Potree } = await import("@pnext/three-loader");
    const potree = new Potree();
    potree.updatePointClouds([pco], camera, renderer);
    renderer.render(scene, camera);

    window.__spikeResult = {
      constructed: true,
      numVisiblePoints: pco.numVisiblePoints,
      error: null,
    };
  } catch (error) {
    window.__spikeResult = {
      constructed: false,
      numVisiblePoints: 0,
      error: error instanceof Error ? error.message : String(error),
    };
  }
}

void run();
```

- [ ] **Step 7: 写失败的 Playwright 测试(RED)—— `apps/studio-web/e2e/potree-spike.spec.ts`**

```typescript
import { expect, test } from "@playwright/test";

test("in-memory PointCloudOctree constructs and renders without any network fetch", async ({
  page,
}) => {
  const pointCloudRequests: string[] = [];
  page.on("request", (request) => {
    const url = request.url();
    if (url.includes("cloud.js") || url.includes(".bin") || url.includes("hierarchy")) {
      pointCloudRequests.push(url);
    }
  });

  const consoleErrors: string[] = [];
  page.on("console", (msg) => {
    if (msg.type() === "error") {
      consoleErrors.push(msg.text());
    }
  });

  await page.goto("/e2e/spike/index.html");
  await page.waitForFunction(() => window.__spikeResult !== undefined, { timeout: 10_000 });

  const result = await page.evaluate(() => window.__spikeResult);

  expect(result?.error).toBeNull();
  expect(result?.constructed).toBe(true);
  expect(result?.numVisiblePoints).toBeGreaterThan(0);
  expect(pointCloudRequests).toEqual([]);
  expect(consoleErrors).toEqual([]);
});
```

- [ ] **Step 8: 运行 Playwright 测试确认通过**

Run: `pnpm --filter studio-web run e2e -- potree-spike`
Expected: PASS。若失败,先读实际报错——常见排查点:`window.__spikeResult` 是否真的被设置(检查 `main.ts` 的 catch 分支)、`buildPointCloudOctree` 抛出的具体错误信息(通常会精确指出哪个字段/方法与库的真实运行时行为不符,照着调整,不要绕过测试断言)。

- [ ] **Step 9: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 Vitest 用例 PASS。

- [ ] **Step 10: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime apps/studio-web/e2e
git commit -m "feat(studio-web): 内存构建 Potree 八叉树节点(绕开文件加载层)"
```

---

### Task 3: api-client —— fetch 封装、鉴权头、错误映射

**Files:**
- Create: `apps/studio-web/src/api-client/errors.ts`
- Create: `apps/studio-web/src/api-client/client.ts`
- Create: `apps/studio-web/src/api-client/client.test.ts`
- Create: `apps/studio-web/.env.example`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `ApiError`/`ErrorCode` 类型
- Produces: `ApiClient`(构造参数 `{baseUrl?, token}`,方法 `get<T>(path): Promise<T>`)、`ApiClientError`(字段 `code`/`status`/`traceId`/`message`)、`describeApiError(error): string`——是 Task 4/5(`useSession`/`useManifest`)与 Task 6(`chunkLoader`)的直接依赖。

- [ ] **Step 1: 创建 `apps/studio-web/.env.example`**

```env
# studio-api 的 REST 基础 URL(边缘部署时指向本地 studio-api 服务)
VITE_STUDIO_API_URL=http://localhost:8080/api/v1
```

- [ ] **Step 2: 创建 `apps/studio-web/src/api-client/errors.ts`**

```typescript
import type { ErrorCode } from "@hdmap/contracts";

/** api-client 抛出的统一错误类型:包装服务端 ApiError 或网络层失败。 */
export class ApiClientError extends Error {
  readonly code: ErrorCode | "NETWORK_ERROR";
  readonly status: number | null;
  readonly traceId: string | null;

  constructor(params: {
    code: ErrorCode | "NETWORK_ERROR";
    message: string;
    status: number | null;
    traceId: string | null;
  }) {
    super(params.message);
    this.name = "ApiClientError";
    this.code = params.code;
    this.status = params.status;
    this.traceId = params.traceId;
  }
}

/** 把 ApiClientError 映射为面向用户的中文提示。 */
export function describeApiError(error: ApiClientError): string {
  switch (error.code) {
    case "UNAUTHORIZED":
      return "登录状态无效,请重新获取访问链接";
    case "FORBIDDEN":
      return "当前账号无权限访问此会话";
    case "SESSION_NOT_FOUND":
      return "会话不存在";
    case "PROJECT_NOT_FOUND":
      return "项目不存在";
    case "ASSET_NOT_FOUND":
      return "点云资产不存在";
    case "ASSET_HASH_MISMATCH":
      return "点云资产哈希校验失败";
    case "ASSET_COORDINATE_ORIGIN_MISSING":
      return "点云资产缺少坐标基准";
    case "ASSET_INCOMPLETE":
      return "点云资产信息不完整";
    case "MANIFEST_NOT_READY":
      return "点云正在处理中";
    case "VALIDATION_ERROR":
      return "请求参数校验失败";
    case "INTERNAL_ERROR":
      return "服务端内部错误";
    case "NETWORK_ERROR":
      return "网络连接失败,请检查网络后重试";
    default:
      return "发生未知错误";
  }
}
```

- [ ] **Step 3: 写失败测试(RED)—— `apps/studio-web/src/api-client/client.test.ts`**

```typescript
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import { ApiClientError } from "./errors.js";

describe("ApiClient", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("injects Authorization header and returns parsed JSON on success", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ id: "session-1" }), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    const result = await client.get<{ id: string }>("/map-sessions/session-1");

    expect(result).toEqual({ id: "session-1" });
    expect(fetchMock).toHaveBeenCalledWith("http://api.test/map-sessions/session-1", {
      headers: { Authorization: "Bearer tok-123" },
    });
  });

  it("throws ApiClientError with server code/message/traceId on non-2xx JSON error", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "trace-1" }), {
        status: 403,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "FORBIDDEN",
      status: 403,
      traceId: "trace-1",
    });
  });

  it("throws ApiClientError with NETWORK_ERROR code when fetch itself rejects", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("Failed to fetch")));

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "NETWORK_ERROR",
    });
  });

  it("throws ApiClientError instances specifically", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("boom")));
    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/x")).rejects.toBeInstanceOf(ApiClientError);
  });
});
```

- [ ] **Step 4: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- client`
Expected: FAIL(`client.ts` 不存在)。

- [ ] **Step 5: 实现 `apps/studio-web/src/api-client/client.ts`(GREEN)**

```typescript
import type { ApiError } from "@hdmap/contracts";
import { ApiClientError } from "./errors.js";

const DEFAULT_BASE_URL =
  (import.meta.env.VITE_STUDIO_API_URL as string | undefined) ?? "http://localhost:8080/api/v1";

export interface ApiClientOptions {
  baseUrl?: string;
  token: string;
}

/**
 * 面向 studio-api 的最小 REST 封装:注入 Authorization 头,把非 2xx 响应统一
 * 解析为 ApiClientError(服务端返回 ApiError JSON 时保留 code/message/traceId;
 * 网络层失败或响应体不是合法 JSON 时归类为 NETWORK_ERROR)。
 */
export class ApiClient {
  private readonly baseUrl: string;
  private readonly token: string;

  constructor(options: ApiClientOptions) {
    this.baseUrl = options.baseUrl ?? DEFAULT_BASE_URL;
    this.token = options.token;
  }

  async get<T>(path: string): Promise<T> {
    let response: Response;
    try {
      response = await fetch(`${this.baseUrl}${path}`, {
        headers: { Authorization: `Bearer ${this.token}` },
      });
    } catch {
      throw new ApiClientError({
        code: "NETWORK_ERROR",
        message: "网络连接失败",
        status: null,
        traceId: null,
      });
    }

    if (!response.ok) {
      throw await toApiClientError(response);
    }

    return (await response.json()) as T;
  }
}

async function toApiClientError(response: Response): Promise<ApiClientError> {
  try {
    const body = (await response.json()) as ApiError;
    return new ApiClientError({
      code: body.code,
      message: body.message,
      status: response.status,
      traceId: body.traceId,
    });
  } catch {
    return new ApiClientError({
      code: "NETWORK_ERROR",
      message: `请求失败(HTTP ${response.status})`,
      status: response.status,
      traceId: null,
    });
  }
}
```

- [ ] **Step 6: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- client`
Expected: PASS(4 个用例)。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/api-client apps/studio-web/.env.example
git commit -m "feat(studio-web): api-client fetch 封装与错误映射"
```

---

### Task 4: session-shell —— URL 解析、鉴权 store、会话门控组件

**Files:**
- Create: `apps/studio-web/src/session-shell/parseSessionUrl.ts`
- Create: `apps/studio-web/src/session-shell/parseSessionUrl.test.ts`
- Create: `apps/studio-web/src/session-shell/useSession.ts`
- Create: `apps/studio-web/src/session-shell/SessionShell.tsx`
- Create: `apps/studio-web/src/session-shell/SessionShell.test.tsx`

**Interfaces:**
- Consumes: Task 3 的 `ApiClient`/`ApiClientError`/`describeApiError`;`@hdmap/contracts` 的 `MapSession`
- Produces: `parseSessionUrl(location): {sessionId, token} | null`、`SessionShell` 组件(props `{sessionId, token, children: (session: MapSession) => ReactNode}`)——是 Task 9 顶层路由拼装的直接依赖。`sessionId`/`token` 全程通过 React props 从解析出的 URL 一路往下传,不引入额外的全局状态 store——组件树只有两三层,props 透传比引入 Zustand 更简单,且同样满足"不持久化"的约束。

- [ ] **Step 1: 写失败测试(RED)—— `parseSessionUrl.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { parseSessionUrl } from "./parseSessionUrl.js";

describe("parseSessionUrl", () => {
  it("parses sessionId from path and token from query string", () => {
    const result = parseSessionUrl({ pathname: "/session/abc-123", search: "?token=jwt-xyz" });
    expect(result).toEqual({ sessionId: "abc-123", token: "jwt-xyz" });
  });

  it("returns null when path doesn't match /session/{id}", () => {
    expect(parseSessionUrl({ pathname: "/", search: "?token=jwt-xyz" })).toBeNull();
  });

  it("returns null when token query param is missing", () => {
    expect(parseSessionUrl({ pathname: "/session/abc-123", search: "" })).toBeNull();
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- parseSessionUrl`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 实现 `parseSessionUrl.ts`(GREEN)**

```typescript
export interface SessionUrlParams {
  sessionId: string;
  token: string;
}

/**
 * 从形如 /session/{sessionId}?token=... 的 URL 中解析会话 ID 与鉴权 token。
 * 解析失败(路径不匹配、缺 token)返回 null,调用方需要展示明确的错误态,
 * 不静默回退到某个默认会话。
 */
export function parseSessionUrl(
  location: Pick<Location, "pathname" | "search">,
): SessionUrlParams | null {
  const match = /^\/session\/([^/]+)\/?$/.exec(location.pathname);
  const sessionId = match?.[1];
  if (!sessionId) {
    return null;
  }

  const token = new URLSearchParams(location.search).get("token");
  if (!token) {
    return null;
  }

  return { sessionId, token };
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- parseSessionUrl`
Expected: PASS(3 个用例)。

- [ ] **Step 5: 创建 `apps/studio-web/src/session-shell/useSession.ts`**

```typescript
import { useQuery } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import type { ApiClientError } from "../api-client/errors.js";

export function useSession(sessionId: string, token: string) {
  return useQuery<MapSession, ApiClientError>({
    queryKey: ["session", sessionId],
    queryFn: () => new ApiClient({ token }).get<MapSession>(`/map-sessions/${sessionId}`),
    retry: false,
  });
}
```

- [ ] **Step 6: 写失败测试(RED)—— `SessionShell.test.tsx`**

```tsx
import type { ReactElement } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { SessionShell } from "./SessionShell.js";

function renderWithQueryClient(ui: ReactElement) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={queryClient}>{ui}</QueryClientProvider>);
}

describe("SessionShell", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("renders loading state before session data arrives", () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(() => new Promise(() => {})),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    expect(screen.getByRole("status")).toHaveTextContent("正在加载会话");
  });

  it("renders blocked error state on 403 without rendering children", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "t1" }), {
          status: 403,
        }),
      ),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
    expect(screen.getByTestId("session-error")).toHaveTextContent("无权限访问");
    expect(screen.queryByText("子内容")).not.toBeInTheDocument();
  });

  it("renders children with session data on success", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            id: "s1",
            projectId: "p1",
            status: "ASSET_INGESTED",
            createdAt: "2026-08-10T00:00:00Z",
          }),
          { status: 200 },
        ),
      ),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {(session) => <div>会话:{session.id}</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByText("会话:s1")).toBeInTheDocument());
  });
});
```

- [ ] **Step 7: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- SessionShell`
Expected: FAIL(`SessionShell.tsx` 不存在)。

- [ ] **Step 8: 实现 `apps/studio-web/src/session-shell/SessionShell.tsx`(GREEN)**

```tsx
import type { ReactNode } from "react";
import type { MapSession } from "@hdmap/contracts";
import { ApiClientError, describeApiError } from "../api-client/errors.js";
import { useSession } from "./useSession.js";

interface SessionShellProps {
  sessionId: string;
  token: string;
  children: (session: MapSession) => ReactNode;
}

/**
 * 会话鉴权门控:未获取到有效会话前不渲染任何子内容(不暴露 3D 画布)。
 * 401/403/404/网络错误都展示明确的全屏阻塞态,不静默。
 */
export function SessionShell({ sessionId, token, children }: SessionShellProps) {
  const { data, error, isLoading } = useSession(sessionId, token);

  if (isLoading) {
    return <div role="status">正在加载会话…</div>;
  }

  if (error) {
    const message = error instanceof ApiClientError ? describeApiError(error) : "发生未知错误";
    return (
      <div role="alert" data-testid="session-error">
        {message}
      </div>
    );
  }

  if (!data) {
    return <div role="alert">会话数据为空</div>;
  }

  return <>{children(data)}</>;
}
```

- [ ] **Step 9: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- SessionShell`
Expected: PASS(3 个用例)。

- [ ] **Step 10: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

- [ ] **Step 11: Commit**

```bash
git add apps/studio-web/src/session-shell
git commit -m "feat(studio-web): session-shell URL 解析与会话门控组件"
```

---

### Task 5: session-shell —— manifest 退避轮询、顶部会话栏

**Files:**
- Create: `apps/studio-web/src/session-shell/useManifest.ts`
- Create: `apps/studio-web/src/session-shell/useManifest.test.ts`
- Create: `apps/studio-web/src/session-shell/SessionTopBar.tsx`
- Create: `apps/studio-web/src/session-shell/SessionTopBar.test.tsx`

**Interfaces:**
- Consumes: Task 3 的 `ApiClient`/`ApiClientError`;`@hdmap/contracts` 的 `ChunkManifest`/`MapSession`
- Produces: `useManifest(sessionId, token)`(TanStack Query hook,409 自动退避轮询)、`shouldRetryManifestFetch`/`manifestRetryDelay`(可单测的纯函数)、`SessionTopBar` 组件——是 Task 9 顶层拼装的直接依赖。manifest 未就绪期间 `useManifest` 返回的 `error` 始终为 `null`(TanStack Query 仍在重试中),Task 9 用 `failureReason` 字段判断"是否正在因 409 轮询"。

- [ ] **Step 1: 写失败测试(RED)—— `useManifest.test.ts`(先测可单测的纯函数部分)**

```typescript
import { describe, expect, it } from "vitest";
import { ApiClientError } from "../api-client/errors.js";
import { manifestRetryDelay, shouldRetryManifestFetch } from "./useManifest.js";

describe("shouldRetryManifestFetch", () => {
  it("returns true for MANIFEST_NOT_READY errors", () => {
    const error = new ApiClientError({
      code: "MANIFEST_NOT_READY",
      message: "处理中",
      status: 409,
      traceId: "t1",
    });
    expect(shouldRetryManifestFetch(error)).toBe(true);
  });

  it("returns false for other ApiClientError codes", () => {
    const error = new ApiClientError({
      code: "SESSION_NOT_FOUND",
      message: "会话不存在",
      status: 404,
      traceId: "t1",
    });
    expect(shouldRetryManifestFetch(error)).toBe(false);
  });

  it("returns false for non-ApiClientError values", () => {
    expect(shouldRetryManifestFetch(new Error("boom"))).toBe(false);
  });
});

describe("manifestRetryDelay", () => {
  it("grows exponentially and caps at 30 seconds", () => {
    expect(manifestRetryDelay(0)).toBe(1000);
    expect(manifestRetryDelay(1)).toBe(2000);
    expect(manifestRetryDelay(4)).toBe(16000);
    expect(manifestRetryDelay(10)).toBe(30000);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- useManifest`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 实现 `apps/studio-web/src/session-shell/useManifest.ts`(GREEN)**

```typescript
import { useQuery } from "@tanstack/react-query";
import type { ChunkManifest } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { ApiClientError } from "../api-client/errors.js";

/** manifest 未就绪(409 MANIFEST_NOT_READY)时应继续轮询;其他错误不重试。 */
export function shouldRetryManifestFetch(error: unknown): boolean {
  return error instanceof ApiClientError && error.code === "MANIFEST_NOT_READY";
}

const MAX_RETRY_DELAY_MS = 30_000;

/** 指数退避:1s → 2s → 4s → ... 最多 30s。 */
export function manifestRetryDelay(attemptIndex: number): number {
  return Math.min(1000 * 2 ** attemptIndex, MAX_RETRY_DELAY_MS);
}

export function useManifest(sessionId: string, token: string) {
  return useQuery<ChunkManifest, ApiClientError>({
    queryKey: ["manifest", sessionId],
    queryFn: () =>
      new ApiClient({ token }).get<ChunkManifest>(
        `/map-sessions/${sessionId}/point-cloud/manifest`,
      ),
    retry: (_failureCount, error) => shouldRetryManifestFetch(error),
    retryDelay: manifestRetryDelay,
  });
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- useManifest`
Expected: PASS(5 个用例)。

- [ ] **Step 5: 写失败测试(RED)—— `SessionTopBar.test.tsx`**

```tsx
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { SessionTopBar } from "./SessionTopBar.js";

const session = {
  id: "s1",
  projectId: "p1",
  status: "ASSET_INGESTED" as const,
  createdAt: "2026-08-10T00:00:00Z",
  pointCloudAssetId: "asset-1",
  createdBy: null,
};

describe("SessionTopBar", () => {
  it("renders session id and status", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("会话:s1");
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("状态:ASSET_INGESTED");
  });

  it("shows placeholder when manifest not loaded yet", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("点云:加载中或尚未绑定");
  });

  it("renders manifest srid/origin/assetId when available", () => {
    render(
      <SessionTopBar
        session={session}
        manifest={{
          pointCloudAssetId: "asset-1",
          srid: 4547,
          origin: { srid: 4547, x: 1.5, y: 2.5, z: 0.25 },
        }}
      />,
    );
    const bar = screen.getByTestId("session-top-bar");
    expect(bar).toHaveTextContent("点云资产:asset-1");
    expect(bar).toHaveTextContent("坐标系:EPSG:4547");
    expect(bar).toHaveTextContent("原点:(1.50, 2.50, 0.25)");
  });
});
```

- [ ] **Step 6: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- SessionTopBar`
Expected: FAIL(`SessionTopBar.tsx` 不存在)。

- [ ] **Step 7: 实现 `apps/studio-web/src/session-shell/SessionTopBar.tsx`(GREEN)**

manifest 里的 `srid`/`origin` 是目前唯一能拿到的点云坐标基准信息来源(`MapSession` 只有 `pointCloudAssetId`,studio-api 尚无 `GET /point-cloud-assets/{assetId}` 端点),因此本组件接收 manifest 的一个子集,而不是完整 `PointCloudAsset`。

```tsx
import type { ChunkManifest, MapSession } from "@hdmap/contracts";

interface SessionTopBarProps {
  session: MapSession;
  manifest: Pick<ChunkManifest, "pointCloudAssetId" | "srid" | "origin"> | null;
}

/** 顶部会话栏:只读展示项目/会话/点云资产/坐标基准,不含任何编辑入口。 */
export function SessionTopBar({ session, manifest }: SessionTopBarProps) {
  return (
    <header data-testid="session-top-bar">
      <span>会话:{session.id}</span>
      <span>状态:{session.status}</span>
      {manifest ? (
        <>
          <span>点云资产:{manifest.pointCloudAssetId}</span>
          <span>坐标系:EPSG:{manifest.srid}</span>
          <span>
            原点:({manifest.origin.x.toFixed(2)}, {manifest.origin.y.toFixed(2)},{" "}
            {manifest.origin.z.toFixed(2)})
          </span>
        </>
      ) : (
        <span>点云:加载中或尚未绑定</span>
      )}
    </header>
  );
}
```

- [ ] **Step 8: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- SessionTopBar`
Expected: PASS(3 个用例)。

- [ ] **Step 9: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

- [ ] **Step 10: Commit**

```bash
git add apps/studio-web/src/session-shell
git commit -m "feat(studio-web): manifest 退避轮询与顶部会话栏"
```

---

### Task 6: point-cloud-runtime —— 逐 chunk 拉取与加载状态

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/chunkLoader.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/chunkLoader.test.ts`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `ChunkDescriptor`
- Produces: `useLoadingStatsStore`(Zustand,`chunkStatus: Record<chunkId, "pending"|"loading"|"loaded"|"failed">`)、`loadChunk(chunk, fetchImpl?): Promise<Float32Array>`——是 Task 7 编排逻辑与 Task 9 状态条的直接依赖。

- [ ] **Step 1: 创建 `apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts`**

```typescript
import { create } from "zustand";

export type ChunkLoadStatus = "pending" | "loading" | "loaded" | "failed";

interface LoadingStatsState {
  chunkStatus: Record<string, ChunkLoadStatus>;
  setChunkStatus: (chunkId: string, status: ChunkLoadStatus) => void;
  reset: () => void;
}

export const useLoadingStatsStore = create<LoadingStatsState>((set) => ({
  chunkStatus: {},
  setChunkStatus: (chunkId, status) =>
    set((state) => ({ chunkStatus: { ...state.chunkStatus, [chunkId]: status } })),
  reset: () => set({ chunkStatus: {} }),
}));
```

- [ ] **Step 2: 写失败测试(RED)—— `chunkLoader.test.ts`**

```typescript
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { chunkRetryDelay, loadChunk } from "./chunkLoader.js";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

describe("chunkRetryDelay", () => {
  it("doubles each attempt starting from 500ms", () => {
    expect(chunkRetryDelay(0)).toBe(500);
    expect(chunkRetryDelay(1)).toBe(1000);
    expect(chunkRetryDelay(2)).toBe(2000);
  });
});

describe("loadChunk", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    useLoadingStatsStore.getState().reset();
  });

  it("returns parsed Float32Array and marks chunk as loaded on success", async () => {
    const positions = new Float32Array([1, 2, 3, 4, 5, 6]);
    const fetchImpl = vi.fn().mockResolvedValue(new Response(positions.buffer, { status: 200 }));

    const result = await loadChunk({ chunkId: "c1", uri: "http://x/c1.bin" }, fetchImpl);

    expect(Array.from(result)).toEqual([1, 2, 3, 4, 5, 6]);
    expect(useLoadingStatsStore.getState().chunkStatus["c1"]).toBe("loaded");
  });

  it("retries on failure and eventually succeeds", async () => {
    const positions = new Float32Array([9, 9, 9]);
    const fetchImpl = vi
      .fn()
      .mockRejectedValueOnce(new Error("network blip"))
      .mockResolvedValueOnce(new Response(positions.buffer, { status: 200 }));

    const promise = loadChunk({ chunkId: "c2", uri: "http://x/c2.bin" }, fetchImpl);
    await vi.advanceTimersByTimeAsync(500);
    const result = await promise;

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    expect(Array.from(result)).toEqual([9, 9, 9]);
  });

  it("marks chunk as failed and throws after exhausting retries", async () => {
    const fetchImpl = vi.fn().mockRejectedValue(new Error("persistent failure"));

    const promise = loadChunk({ chunkId: "c3", uri: "http://x/c3.bin" }, fetchImpl);
    const expectation = expect(promise).rejects.toThrow("persistent failure");
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await expectation;
    expect(useLoadingStatsStore.getState().chunkStatus["c3"]).toBe("failed");
  });
});
```

- [ ] **Step 3: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- chunkLoader`
Expected: FAIL(`chunkLoader.ts` 不存在)。

- [ ] **Step 4: 实现 `apps/studio-web/src/point-cloud-runtime/chunkLoader.ts`(GREEN)**

```typescript
import type { ChunkDescriptor } from "@hdmap/contracts";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

const MAX_ATTEMPTS = 4;
const BASE_DELAY_MS = 500;

/** 单个 chunk 重试延迟:500ms → 1s → 2s(指数退避)。 */
export function chunkRetryDelay(attemptIndex: number): number {
  return BASE_DELAY_MS * 2 ** attemptIndex;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * 拉取单个 chunk 的二进制点位数据(预签名 URL 返回 application/octet-stream,
 * 按 M0-3 约定为 x,y,z 交错排列的 Float32Array)。失败按指数退避重试,最多
 * MAX_ATTEMPTS 次;全部失败后抛出错误——调用方(Task 7 的编排逻辑)负责决定
 * "跳过这个 chunk、继续渲染其余部分",而不是让整个视图崩溃或静默丢弃数据。
 */
export async function loadChunk(
  chunk: Pick<ChunkDescriptor, "chunkId" | "uri">,
  fetchImpl: typeof fetch = fetch,
): Promise<Float32Array> {
  const setStatus = useLoadingStatsStore.getState().setChunkStatus;
  setStatus(chunk.chunkId, "loading");

  let lastError: unknown;
  for (let attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
    try {
      const response = await fetchImpl(chunk.uri);
      if (!response.ok) {
        throw new Error(`chunk ${chunk.chunkId} 请求失败:HTTP ${response.status}`);
      }
      const buffer = await response.arrayBuffer();
      setStatus(chunk.chunkId, "loaded");
      return new Float32Array(buffer);
    } catch (error) {
      lastError = error;
      if (attempt < MAX_ATTEMPTS - 1) {
        await sleep(chunkRetryDelay(attempt));
      }
    }
  }

  setStatus(chunk.chunkId, "failed");
  throw lastError instanceof Error ? lastError : new Error(`chunk ${chunk.chunkId} 加载失败`);
}
```

- [ ] **Step 5: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- chunkLoader`
Expected: PASS(4 个用例)。

- [ ] **Step 6: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime/loadingStatsStore.ts apps/studio-web/src/point-cloud-runtime/chunkLoader.ts apps/studio-web/src/point-cloud-runtime/chunkLoader.test.ts
git commit -m "feat(studio-web): 逐 chunk 拉取(退避重试)与加载状态 store"
```

---

### Task 7: point-cloud-runtime —— manifest → 八叉树构建计划 + 端到端编排

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/octreeAdapter.test.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.test.ts`

**Interfaces:**
- Consumes: Task 2 的 `buildPointCloudOctree`;Task 6 的 `loadChunk`;`@hdmap/contracts` 的 `ChunkDescriptor`/`ChunkManifest`
- Produces: `planOctree(manifest): OctreePlan`(纯函数)、`loadPointCloudOctree(manifest): Promise<PointCloudOctree>`(编排)——是 Task 8(`SceneCanvas`)的直接依赖。

- [ ] **Step 1: 写失败测试(RED)—— `octreeAdapter.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import type { ChunkDescriptor } from "@hdmap/contracts";
import { planOctree } from "./octreeAdapter.js";

function chunk(
  id: string,
  box: [number, number, number, number, number, number],
): ChunkDescriptor {
  return { chunkId: id, lod: 0, boundingBox: box, pointCount: 10, uri: `http://x/${id}.bin` };
}

describe("planOctree", () => {
  it("computes root bounding box as the union of all chunk bounding boxes", () => {
    const plan = planOctree({
      chunks: [chunk("a", [0, 0, 0, 5, 5, 5]), chunk("b", [5, 5, 5, 10, 10, 10])],
    });

    expect(plan.rootBoundingBox.min.toArray()).toEqual([0, 0, 0]);
    expect(plan.rootBoundingBox.max.toArray()).toEqual([10, 10, 10]);
    expect(plan.leaves).toHaveLength(2);
    expect(plan.leaves.map((leaf) => leaf.id)).toEqual(["a", "b"]);
  });

  it("throws when manifest has no chunks", () => {
    expect(() => planOctree({ chunks: [] })).toThrow(/不含任何 chunk/);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- octreeAdapter`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 实现 `apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts`(GREEN)**

```typescript
import { Box3, Vector3 } from "three";
import type { ChunkDescriptor, ChunkManifest } from "@hdmap/contracts";

export interface OctreeLeafPlan {
  id: string;
  boundingBox: Box3;
  chunk: ChunkDescriptor;
}

export interface OctreePlan {
  rootBoundingBox: Box3;
  leaves: OctreeLeafPlan[];
}

/**
 * 纯函数:把 ChunkManifest 的扁平 chunk 列表转换成"单层八叉树构建计划"
 * (root 包围盒 = 所有 chunk 包围盒的并集)。不触碰网络、不触碰 Three.js/Potree
 * 渲染对象,只做几何计算,方便独立单测。
 */
export function planOctree(manifest: Pick<ChunkManifest, "chunks">): OctreePlan {
  if (manifest.chunks.length === 0) {
    throw new Error("planOctree: manifest 不含任何 chunk");
  }

  const leaves: OctreeLeafPlan[] = manifest.chunks.map((chunk) => ({
    id: chunk.chunkId,
    boundingBox: boundingBoxFromDescriptor(chunk),
    chunk,
  }));

  const rootBoundingBox = leaves[0]!.boundingBox.clone();
  for (const leaf of leaves.slice(1)) {
    rootBoundingBox.union(leaf.boundingBox);
  }

  return { rootBoundingBox, leaves };
}

function boundingBoxFromDescriptor(chunk: ChunkDescriptor): Box3 {
  const [minX, minY, minZ, maxX, maxY, maxZ] = chunk.boundingBox;
  return new Box3(new Vector3(minX, minY, minZ), new Vector3(maxX, maxY, maxZ));
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- octreeAdapter`
Expected: PASS(2 个用例)。

- [ ] **Step 5: 写失败测试(RED)—— `loadPointCloudOctree.test.ts`**

用 `vi.spyOn` 打桩 `buildPointCloudOctree`(Task 2 已验证过其内部实现,这里只测编排逻辑:哪些 chunk 被传给它、部分失败如何处理),避免在 jsdom 下触发 `PointCloudOctree` 构造所需的真实 Canvas。

```typescript
import { Box3 } from "three";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ChunkDescriptor } from "@hdmap/contracts";
import { loadPointCloudOctree } from "./loadPointCloudOctree.js";
import * as buildModule from "./buildPointCloudOctree.js";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

function chunk(
  id: string,
  box: [number, number, number, number, number, number],
): ChunkDescriptor {
  return { chunkId: id, lod: 0, boundingBox: box, pointCount: 1, uri: `http://x/${id}.bin` };
}

describe("loadPointCloudOctree", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    useLoadingStatsStore.getState().reset();
  });

  it("builds a point cloud octree from all successfully loaded chunks", async () => {
    const positions = new Float32Array([1, 1, 1]);
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(new Response(positions.buffer, { status: 200 })),
    );
    const buildSpy = vi
      .spyOn(buildModule, "buildPointCloudOctree")
      .mockReturnValue({} as ReturnType<typeof buildModule.buildPointCloudOctree>);

    await loadPointCloudOctree({
      chunks: [chunk("a", [0, 0, 0, 1, 1, 1]), chunk("b", [1, 1, 1, 2, 2, 2])],
    });

    expect(buildSpy).toHaveBeenCalledTimes(1);
    const [rootBoundingBox, leaves] = buildSpy.mock.calls[0]!;
    expect(rootBoundingBox).toBeInstanceOf(Box3);
    expect(leaves).toHaveLength(2);
  });

  it("skips chunks that fail to load and still builds from the remaining ones", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        if (url.includes("bad")) {
          throw new Error("network error");
        }
        return new Response(new Float32Array([2, 2, 2]).buffer, { status: 200 });
      }),
    );
    const buildSpy = vi
      .spyOn(buildModule, "buildPointCloudOctree")
      .mockReturnValue({} as ReturnType<typeof buildModule.buildPointCloudOctree>);

    const promise = loadPointCloudOctree({
      chunks: [chunk("good", [0, 0, 0, 1, 1, 1]), chunk("bad", [1, 1, 1, 2, 2, 2])],
    });
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await promise;

    const [, leaves] = buildSpy.mock.calls[0]!;
    expect(leaves).toHaveLength(1);
    expect(leaves[0]?.id).toBe("good");
  });

  it("throws when every chunk fails to load", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("down")));

    const promise = loadPointCloudOctree({ chunks: [chunk("a", [0, 0, 0, 1, 1, 1])] });
    const expectation = expect(promise).rejects.toThrow(/全部 chunk 加载失败/);
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await expectation;
  });
});
```

- [ ] **Step 6: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- loadPointCloudOctree`
Expected: FAIL(模块不存在)。

- [ ] **Step 7: 实现 `apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts`(GREEN)**

```typescript
import type { Box3 } from "three";
import type { ChunkManifest } from "@hdmap/contracts";
import type { PointCloudOctree } from "@pnext/three-loader";
import { buildPointCloudOctree } from "./buildPointCloudOctree.js";
import { loadChunk } from "./chunkLoader.js";
import { planOctree } from "./octreeAdapter.js";

interface LoadedLeaf {
  id: string;
  boundingBox: Box3;
  positions: Float32Array;
}

/**
 * 编排:manifest → 并发拉取全部 chunk 二进制 → 内存构建 PointCloudOctree。
 * 单个 chunk 拉取失败(重试耗尽后)不会让整体失败——跳过该 chunk,继续用其余
 * chunk 构建点云;失败状态已经在 loadChunk 里写入 loadingStatsStore 供状态条
 * 展示"部分区块加载失败"。若全部 chunk 都失败则抛出错误(没有任何数据可渲染),
 * 不静默展示一个空场景。
 */
export async function loadPointCloudOctree(
  manifest: Pick<ChunkManifest, "chunks">,
): Promise<PointCloudOctree> {
  const plan = planOctree(manifest);

  const settled = await Promise.allSettled(
    plan.leaves.map(
      async (leaf): Promise<LoadedLeaf> => ({
        id: leaf.id,
        boundingBox: leaf.boundingBox,
        positions: await loadChunk(leaf.chunk),
      }),
    ),
  );

  const succeeded = settled
    .filter(
      (result): result is PromiseFulfilledResult<LoadedLeaf> => result.status === "fulfilled",
    )
    .map((result) => result.value);

  if (succeeded.length === 0) {
    throw new Error("loadPointCloudOctree: 全部 chunk 加载失败,无可渲染数据");
  }

  return buildPointCloudOctree(plan.rootBoundingBox, succeeded);
}
```

- [ ] **Step 8: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- loadPointCloudOctree`
Expected: PASS(3 个用例)。

- [ ] **Step 9: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

- [ ] **Step 10: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime/octreeAdapter.ts apps/studio-web/src/point-cloud-runtime/octreeAdapter.test.ts apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.ts apps/studio-web/src/point-cloud-runtime/loadPointCloudOctree.test.ts
git commit -m "feat(studio-web): manifest → 八叉树构建计划与端到端加载编排"
```

---

### Task 8: scene-renderer —— Three.js 场景/相机挂载点云

**Files:**
- Create: `apps/studio-web/src/scene-renderer/cameraControls.ts`
- Create: `apps/studio-web/src/scene-renderer/cameraControls.test.ts`
- Create: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`

**Interfaces:**
- Consumes: Task 7 的 `loadPointCloudOctree`/`planOctree`;`@hdmap/contracts` 的 `ChunkManifest`
- Produces: `computeResetView(boundingBox)`/`computeTrajectoryFocusView(positions)`(纯函数,单测覆盖)、`SceneCanvas` 组件(props `{manifest: ChunkManifest}`)——是 Task 9 顶层拼装的直接依赖。

**说明(不是遗漏,是明确决定):** `SceneCanvas` 依赖真实 `WebGLRenderer`,jsdom 没有 WebGL 上下文,和 Task 2 里 `PointCloudOctree` 构造需要真实 Canvas 2D 上下文是同一类限制——本任务不为 `SceneCanvas.tsx` 写 Vitest 组件测试,渲染是否正确由 Task 9 的手动冒烟验证与 Task 11 的 Playwright e2e 覆盖。

- [ ] **Step 1: 写失败测试(RED)—— `cameraControls.test.ts`**

```typescript
import { Box3, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";

describe("computeResetView", () => {
  it("positions camera outside the bounding box, looking at its center", () => {
    const box = new Box3(new Vector3(0, 0, 0), new Vector3(10, 10, 10));
    const view = computeResetView(box);

    expect(view.target.toArray()).toEqual([5, 5, 5]);
    expect(view.position.x).toBeGreaterThan(5);
    expect(view.position.y).toBeGreaterThan(5);
    expect(view.position.z).toBeGreaterThan(5);
  });
});

describe("computeTrajectoryFocusView", () => {
  it("returns null for an empty trajectory", () => {
    expect(computeTrajectoryFocusView([])).toBeNull();
  });

  it("computes a view centered on the trajectory's bounding box", () => {
    const view = computeTrajectoryFocusView([
      [0, 0, 0],
      [10, 0, 0],
      [10, 10, 0],
    ]);

    expect(view?.target.toArray()).toEqual([5, 5, 0]);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- cameraControls`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 实现 `apps/studio-web/src/scene-renderer/cameraControls.ts`(GREEN)**

```typescript
import { Box3, Vector3 } from "three";

const DEFAULT_VIEW_DISTANCE_FACTOR = 1.5;

/**
 * 计算"复位"视角:相机放在包围盒外侧等距位置,看向包围盒中心。
 * 不修改任何 Object3D,只返回坐标,方便单测;调用方(SceneCanvas)负责真正
 * 把结果应用到 camera/controls 上。
 */
export function computeResetView(boundingBox: Box3): { position: Vector3; target: Vector3 } {
  const center = boundingBox.getCenter(new Vector3());
  const size = boundingBox.getSize(new Vector3());
  const radius = Math.max(size.x, size.y, size.z, 1) * DEFAULT_VIEW_DISTANCE_FACTOR;

  return {
    position: new Vector3(center.x + radius, center.y + radius, center.z + radius),
    target: center,
  };
}

/**
 * 聚焦轨迹(对应 R 快捷键):相机看向轨迹包围盒中心,复用 computeResetView 的
 * 取景逻辑,入参是轨迹关键帧坐标而不是点云包围盒。空轨迹返回 null,调用方
 * 应保持当前视角不变。
 */
export function computeTrajectoryFocusView(
  positions: [number, number, number][],
): { position: Vector3; target: Vector3 } | null {
  if (positions.length === 0) {
    return null;
  }

  const box = new Box3();
  for (const [x, y, z] of positions) {
    box.expandByPoint(new Vector3(x, y, z));
  }

  return computeResetView(box);
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- cameraControls`
Expected: PASS(3 个用例)。

- [ ] **Step 5: 创建 `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`**

```tsx
import { useEffect, useRef, useState } from "react";
import { AxesHelper, PerspectiveCamera, Scene, WebGLRenderer } from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView } from "./cameraControls.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
}

/**
 * Three.js 场景/相机/渲染循环的挂载点。点云用 Task 7 的编排逻辑异步加载,
 * 每帧调用 potree.updatePointClouds() 驱动视锥剔除与可见性调度(单层八叉树下
 * 主要价值是相机外的 chunk 不进入渲染管线,而不是多级 LOD 切换)。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }

    const scene = new Scene();
    scene.add(new AxesHelper(5));

    const camera = new PerspectiveCamera(
      60,
      container.clientWidth / container.clientHeight,
      0.1,
      100_000,
    );

    const { rootBoundingBox } = planOctree(manifest);
    const initialView = computeResetView(rootBoundingBox);
    camera.position.copy(initialView.position);
    camera.lookAt(initialView.target);

    const renderer = new WebGLRenderer({ antialias: true });
    renderer.setSize(container.clientWidth, container.clientHeight);
    container.appendChild(renderer.domElement);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.target.copy(initialView.target);
    controls.enableDamping = true;

    const potree = new Potree();
    let pointCloud: PointCloudOctree | null = null;
    let disposed = false;
    let frameId: number;

    loadPointCloudOctree(manifest)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloud = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        setLoadError(error instanceof Error ? error.message : String(error));
      });

    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();
      if (pointCloud) {
        potree.updatePointClouds([pointCloud], camera, renderer);
      }
      renderer.render(scene, camera);
    }
    animate();

    function handleResize() {
      camera.aspect = container.clientWidth / container.clientHeight;
      camera.updateProjectionMatrix();
      renderer.setSize(container.clientWidth, container.clientHeight);
    }
    window.addEventListener("resize", handleResize);

    return () => {
      disposed = true;
      cancelAnimationFrame(frameId);
      window.removeEventListener("resize", handleResize);
      controls.dispose();
      renderer.dispose();
      container.removeChild(renderer.domElement);
    };
  }, [manifest]);

  return (
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
```

- [ ] **Step 6: 跑一遍完整测试套件确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS(`SceneCanvas.tsx` 无对应测试文件,属预期)。

Run: `pnpm --filter studio-web run typecheck`
Expected: 无错误退出。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/scene-renderer
git commit -m "feat(studio-web): Three.js 场景/相机挂载点云"
```

---

### Task 9: scene-renderer 轨迹/状态条 + 顶层拼装(可运行里程碑)

**Files:**
- Create: `apps/studio-web/src/scene-renderer/TrajectoryLine.ts`
- Create: `apps/studio-web/src/scene-renderer/TrajectoryLine.test.ts`
- Create: `apps/studio-web/src/scene-renderer/StatusBar.tsx`
- Create: `apps/studio-web/src/scene-renderer/StatusBar.test.tsx`
- Modify: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`(接入轨迹渲染与 Home/R 快捷键)
- Modify: `apps/studio-web/src/App.tsx`(替换为完整会话页拼装)
- Create: `apps/studio-web/src/App.test.tsx`

**Interfaces:**
- Consumes: Task 5 的 `SessionShell`/`SessionTopBar`/`useManifest`;Task 6 的 `useLoadingStatsStore`;Task 8 的 `SceneCanvas`/`cameraControls`
- Produces: 完整可运行的会话页——本任务完成后 `pnpm --filter studio-web run dev` 打开合法会话链接应该能看到点云、轨迹、顶部会话栏、底部状态条。

- [ ] **Step 1: 写失败测试(RED)—— `TrajectoryLine.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import type { TrajectoryKeyframe } from "@hdmap/contracts";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";

function keyframe(sequence: number, position: [number, number, number]): TrajectoryKeyframe {
  return { sequence, position, headingDeg: 0, timestamp: "2026-08-10T00:00:00Z" };
}

describe("buildTrajectoryLine", () => {
  it("orders vertices by sequence and encodes them into the line geometry", () => {
    const line = buildTrajectoryLine([keyframe(1, [10, 10, 10]), keyframe(0, [0, 0, 0])]);

    const positionAttr = line.geometry.getAttribute("position");
    expect(Array.from(positionAttr.array)).toEqual([0, 0, 0, 10, 10, 10]);
  });
});

describe("trajectoryPositions", () => {
  it("extracts position tuples in input order", () => {
    const result = trajectoryPositions([keyframe(0, [1, 2, 3]), keyframe(1, [4, 5, 6])]);
    expect(result).toEqual([
      [1, 2, 3],
      [4, 5, 6],
    ]);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- TrajectoryLine`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 实现 `apps/studio-web/src/scene-renderer/TrajectoryLine.ts`(GREEN)**

```typescript
import { BufferGeometry, Float32BufferAttribute, Line, LineBasicMaterial } from "three";
import type { TrajectoryKeyframe } from "@hdmap/contracts";

/**
 * 把轨迹关键帧序列转换为一条 THREE.Line。按 sequence 升序连接,不做插值/平滑,
 * 与蓝图"机器人轨迹以三维折线表示"的要求一致。
 */
export function buildTrajectoryLine(
  keyframes: TrajectoryKeyframe[],
): Line<BufferGeometry, LineBasicMaterial> {
  const sorted = [...keyframes].sort((a, b) => a.sequence - b.sequence);
  const positions = new Float32Array(sorted.length * 3);
  sorted.forEach((keyframe, index) => {
    positions[index * 3] = keyframe.position[0]!;
    positions[index * 3 + 1] = keyframe.position[1]!;
    positions[index * 3 + 2] = keyframe.position[2]!;
  });

  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(positions, 3));

  const material = new LineBasicMaterial({ color: 0xffaa00 });
  return new Line(geometry, material);
}

/** 提取轨迹关键帧坐标数组,供 cameraControls.computeTrajectoryFocusView 使用。 */
export function trajectoryPositions(keyframes: TrajectoryKeyframe[]): [number, number, number][] {
  return keyframes.map(
    (keyframe) => [keyframe.position[0]!, keyframe.position[1]!, keyframe.position[2]!] as const,
  ) as [number, number, number][];
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- TrajectoryLine`
Expected: PASS(2 个用例)。

- [ ] **Step 5: 写失败测试(RED)—— `StatusBar.test.tsx`**

```tsx
import { render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StatusBar } from "./StatusBar.js";
import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

describe("StatusBar", () => {
  afterEach(() => {
    useLoadingStatsStore.getState().reset();
  });

  it("shows loaded/total chunk counts", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "loaded");
    useLoadingStatsStore.getState().setChunkStatus("b", "loading");

    render(<StatusBar />);

    expect(screen.getByTestId("status-bar")).toHaveTextContent("区块加载:1/2");
  });

  it("shows a warning when some chunks failed to load", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "failed");

    render(<StatusBar />);

    expect(screen.getByRole("alert")).toHaveTextContent("部分区块加载失败:1");
  });

  it("does not show a warning when nothing failed", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "loaded");

    render(<StatusBar />);

    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});
```

- [ ] **Step 6: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- StatusBar`
Expected: FAIL(`StatusBar.tsx` 不存在)。

- [ ] **Step 7: 实现 `apps/studio-web/src/scene-renderer/StatusBar.tsx`(GREEN)**

```tsx
import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

/**
 * 底部状态条:chunk 加载/失败统计。真实多级 LOD 与帧率展示留待后续性能
 * 里程碑——M0 单 LOD 下没有有意义的 LOD 切换数字可展示。
 */
export function StatusBar() {
  const chunkStatus = useLoadingStatsStore((state) => state.chunkStatus);
  const statuses = Object.values(chunkStatus);
  const loaded = statuses.filter((status) => status === "loaded").length;
  const failed = statuses.filter((status) => status === "failed").length;
  const total = statuses.length;

  return (
    <footer data-testid="status-bar">
      <span>
        区块加载:{loaded}/{total}
      </span>
      {failed > 0 ? <span role="alert">部分区块加载失败:{failed}</span> : null}
    </footer>
  );
}
```

- [ ] **Step 8: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- StatusBar`
Expected: PASS(3 个用例)。

- [ ] **Step 9: 修改 `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`(接入轨迹渲染与 Home/R 快捷键),替换 Task 8 写入的全部内容**

```tsx
import { useEffect, useRef, useState } from "react";
import { AxesHelper, PerspectiveCamera, Scene, WebGLRenderer } from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
}

interface View {
  position: { x: number; y: number; z: number };
  target: { x: number; y: number; z: number };
}

/**
 * Three.js 场景/相机/渲染循环的挂载点。点云用 Task 7 的编排逻辑异步加载,
 * 每帧调用 potree.updatePointClouds() 驱动视锥剔除与可见性调度。Home 复位到
 * 点云整体包围盒视角,R 聚焦轨迹——都是相机参数切换,不修改任何对象坐标。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }

    const scene = new Scene();
    scene.add(new AxesHelper(5));
    scene.add(buildTrajectoryLine(manifest.trajectory));

    const camera = new PerspectiveCamera(
      60,
      container.clientWidth / container.clientHeight,
      0.1,
      100_000,
    );

    const { rootBoundingBox } = planOctree(manifest);
    const initialView = computeResetView(rootBoundingBox);
    camera.position.copy(initialView.position);
    camera.lookAt(initialView.target);

    const renderer = new WebGLRenderer({ antialias: true });
    renderer.setSize(container.clientWidth, container.clientHeight);
    container.appendChild(renderer.domElement);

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
    let pointCloud: PointCloudOctree | null = null;
    let disposed = false;
    let frameId: number;

    loadPointCloudOctree(manifest)
      .then((pco) => {
        if (disposed) {
          return;
        }
        pointCloud = pco;
        scene.add(pco);
      })
      .catch((error: unknown) => {
        setLoadError(error instanceof Error ? error.message : String(error));
      });

    function animate() {
      frameId = requestAnimationFrame(animate);
      controls.update();
      if (pointCloud) {
        potree.updatePointClouds([pointCloud], camera, renderer);
      }
      renderer.render(scene, camera);
    }
    animate();

    function handleResize() {
      camera.aspect = container.clientWidth / container.clientHeight;
      camera.updateProjectionMatrix();
      renderer.setSize(container.clientWidth, container.clientHeight);
    }
    window.addEventListener("resize", handleResize);

    return () => {
      disposed = true;
      cancelAnimationFrame(frameId);
      window.removeEventListener("resize", handleResize);
      window.removeEventListener("keydown", handleKeyDown);
      controls.dispose();
      renderer.dispose();
      container.removeChild(renderer.domElement);
    };
  }, [manifest]);

  return (
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
```

- [ ] **Step 10: 写失败测试(RED)—— `apps/studio-web/src/App.test.tsx`**

只覆盖会在 `SceneCanvas` 之前返回的门控状态(无效 URL、会话被拒、manifest 处理中)——`SceneCanvas` 依赖真实 WebGL,jsdom 测不了,这部分留给 Task 11 的 Playwright e2e。

```tsx
import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import App from "./App.js";

function setUrl(path: string) {
  window.history.pushState(null, "", path);
}

describe("App", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    setUrl("/");
  });

  it("shows an error for a URL missing sessionId/token", () => {
    setUrl("/");
    render(<App />);
    expect(screen.getByRole("alert")).toHaveTextContent("无效的会话链接");
  });

  it("shows a blocked state when the session request is forbidden", async () => {
    setUrl("/session/s1?token=tok");
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "t1" }), {
          status: 403,
        }),
      ),
    );

    render(<App />);

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
  });

  it("shows a processing state while the manifest is not ready", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(
          JSON.stringify({ code: "MANIFEST_NOT_READY", message: "处理中", traceId: "t1" }),
          { status: 409 },
        );
      }
      return new Response(
        JSON.stringify({
          id: "s1",
          projectId: "p1",
          status: "ASSET_INGESTED",
          createdAt: "2026-08-10T00:00:00Z",
        }),
        { status: 200 },
      );
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("点云正在处理中"), {
      timeout: 5_000,
    });
  });
});
```

- [ ] **Step 11: 运行测试确认失败**

Run: `pnpm --filter studio-web run test -- App`
Expected: FAIL(`App.tsx` 还是 Task 1 的最小占位版本,不满足断言)。

- [ ] **Step 12: 替换 `apps/studio-web/src/App.tsx`(GREEN),替换 Task 1 写入的全部内容**

```tsx
import { useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { SessionShell } from "./session-shell/SessionShell.js";
import { SessionTopBar } from "./session-shell/SessionTopBar.js";
import { useManifest } from "./session-shell/useManifest.js";
import { parseSessionUrl } from "./session-shell/parseSessionUrl.js";
import { ApiClientError, describeApiError } from "./api-client/errors.js";
import { SceneCanvas } from "./scene-renderer/SceneCanvas.js";
import { StatusBar } from "./scene-renderer/StatusBar.js";

interface SessionContentProps {
  session: MapSession;
  sessionId: string;
  token: string;
}

function SessionContent({ session, sessionId, token }: SessionContentProps) {
  const { data: manifest, error, isLoading, failureReason } = useManifest(sessionId, token);

  const isProcessing =
    failureReason instanceof ApiClientError && failureReason.code === "MANIFEST_NOT_READY";

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100vh" }}>
      <SessionTopBar session={session} manifest={manifest ?? null} />
      <div style={{ flex: 1, position: "relative" }}>
        {isLoading || isProcessing ? (
          <div role="status">点云正在处理中…</div>
        ) : error ? (
          <div role="alert" data-testid="manifest-error">
            {error instanceof ApiClientError ? describeApiError(error) : "发生未知错误"}
          </div>
        ) : manifest ? (
          <>
            <SceneCanvas manifest={manifest} />
            <StatusBar />
          </>
        ) : (
          <div role="alert">manifest 数据为空</div>
        )}
      </div>
    </div>
  );
}

function App() {
  const [queryClient] = useState(() => new QueryClient());
  const [sessionParams] = useState(() => parseSessionUrl(window.location));

  if (!sessionParams) {
    return <div role="alert">无效的会话链接,请检查 URL 是否包含 sessionId 与 token</div>;
  }

  return (
    <QueryClientProvider client={queryClient}>
      <SessionShell sessionId={sessionParams.sessionId} token={sessionParams.token}>
        {(session) => (
          <SessionContent
            session={session}
            sessionId={sessionParams.sessionId}
            token={sessionParams.token}
          />
        )}
      </SessionShell>
    </QueryClientProvider>
  );
}

export default App;
```

- [ ] **Step 13: 运行测试确认通过**

Run: `pnpm --filter studio-web run test -- App`
Expected: PASS(3 个用例)。

- [ ] **Step 14: 跑一遍完整测试套件与类型检查确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

Run: `pnpm --filter studio-web run typecheck`
Expected: 无错误退出。

- [ ] **Step 15: 手动冒烟验证(真实浏览器,不是自动化测试)**

这是本计划第一次端到端可视验证,在写自动化 e2e(Task 11)之前先用肉眼确认整个链路真的能跑通:

1. 确保 `docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build` 已启动整栈(postgres/minio/studio-api/asset-worker)。
2. 用 M0-3 已有的夹具流程注册一个点云资产并触发 `asset-worker` 处理(参考 `services/asset-worker/test/processAsset.integration.test.ts` 里 fixture 注册的方式,或直接复用 M0-3 的 `tiny-cube.pcd`/`tiny-trajectory.json`),记录返回的 `sessionId`。
3. 调用 `POST /api/v1/dev/tokens`(`{"subject":"smoke-test","roles":["MAP_EDITOR"]}`)拿到测试 token。
4. `pnpm --filter studio-web run dev`,浏览器打开 `http://localhost:5173/session/{sessionId}?token={token}`。
5. Expected:顶部会话栏显示会话 ID、坐标系、点云资产 ID;中央画布出现点云与一条橙色轨迹线;底部状态条显示区块加载数;鼠标拖拽可环绕/缩放;按 `Home` 复位视角;按 `R` 聚焦轨迹;浏览器控制台无报错。
6. 把 URL 的 `token` 参数删掉重新打开,Expected:显示"无效的会话链接"。
7. 用一个不含 `MAP_EDITOR`/`MAP_REVIEWER`/`DEPLOYMENT_MANAGER`/`SYSTEM_WORKER` 角色的 token(或直接用错误的 token 字符串)打开,Expected:显示会话鉴权阻塞态,画布不渲染。

- [ ] **Step 16: Commit**

```bash
git add apps/studio-web/src
git commit -m "feat(studio-web): 轨迹渲染、状态条与会话页顶层拼装"
```

---

### Task 10: e2e fixture —— 跨多 chunk 合成点云生成与真实链路注册

**Files:**
- Modify: `apps/studio-web/package.json`(新增 `@aws-sdk/client-s3` devDependency,供 e2e 夹具脚本直连 MinIO)
- Create: `apps/studio-web/e2e/fixtures/generate-multi-chunk-cloud.mjs`
- Create: `apps/studio-web/e2e/fixtures/multi-chunk-cloud.pcd`(生成器的确定性输出,直接提交)
- Create: `apps/studio-web/e2e/fixtures/multi-chunk-trajectory.json`(生成器的确定性输出,直接提交)
- Create: `apps/studio-web/e2e/registerFixture.ts`

**Interfaces:**
- Consumes: studio-api 的 `POST /map-projects`、`POST /map-projects/{projectId}/sessions`、`POST /gateway/assets`、`POST /dev/tokens`;asset-worker 的 `POST /internal/process-asset`(M0-3 已实现,同步返回,调用方无需轮询)
- Produces: `registerFixture(): Promise<{sessionId, viewerToken, wrongRoleToken}>`——是 Task 11 e2e 测试的直接依赖。

- [ ] **Step 1: 在 `apps/studio-web/package.json` 的 `devDependencies` 追加**

```json
    "@aws-sdk/client-s3": "^3.637.0",
```

Run: `pnpm install`

- [ ] **Step 2: 创建 `apps/studio-web/e2e/fixtures/generate-multi-chunk-cloud.mjs`**

用固定种子的确定性伪随机数生成跨 4 个 10m×10m 网格 chunk(与 asset-worker 默认 `cellSizeMeters=10` 对齐)的合成点云,以及一段跨越这 4 个 chunk 的轨迹。

```javascript
import { writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));

function mulberry32(seed) {
  return function () {
    seed |= 0;
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const rand = mulberry32(42);
const points = [];
// 跨 4 个 10m x 10m 网格 chunk:(0,0)/(1,0)/(0,1)/(1,1)。
for (let i = 0; i < 800; i++) {
  const x = rand() * 20;
  const y = rand() * 20;
  const z = 0.5 + rand() * 1.5;
  points.push([x, y, z]);
}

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
];
const body = points.map(([x, y, z]) => `${x.toFixed(4)} ${y.toFixed(4)} ${z.toFixed(4)}`);
writeFileSync(join(__dirname, "multi-chunk-cloud.pcd"), header.concat(body).join("\n") + "\n");

const trajectory = [
  { sequence: 0, position: [1, 1, 1], headingDeg: 0, timestamp: "2026-08-10T00:00:00Z" },
  { sequence: 1, position: [10, 1, 1], headingDeg: 90, timestamp: "2026-08-10T00:00:05Z" },
  { sequence: 2, position: [10, 10, 1], headingDeg: 180, timestamp: "2026-08-10T00:00:10Z" },
  { sequence: 3, position: [1, 10, 1], headingDeg: 270, timestamp: "2026-08-10T00:00:15Z" },
];
writeFileSync(
  join(__dirname, "multi-chunk-trajectory.json"),
  JSON.stringify(trajectory, null, 2) + "\n",
);

console.log(`Generated ${points.length} points across 4 grid chunks.`);
```

- [ ] **Step 3: 运行生成器,提交其确定性输出**

Run: `node apps/studio-web/e2e/fixtures/generate-multi-chunk-cloud.mjs`
Expected: 输出 `Generated 800 points across 4 grid chunks.`,在 `apps/studio-web/e2e/fixtures/` 下生成 `multi-chunk-cloud.pcd` 与 `multi-chunk-trajectory.json` 两个文件。固定种子保证每次运行输出字节一致。

- [ ] **Step 4: 创建 `apps/studio-web/e2e/registerFixture.ts`**

```typescript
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
  wrongRoleToken: string;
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
  // ROBOT_GATEWAY 不在会话/manifest 读取端点允许的角色列表里,用于验证鉴权阻断。
  const wrongRoleToken = await issueToken("e2e-wrong-role", ["ROBOT_GATEWAY"]);

  return { sessionId: session.id, viewerToken, wrongRoleToken };
}
```

- [ ] **Step 5: 手动验证脚本本身能跑通(需要整栈已启动)**

确保 `docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build` 已启动。

Run:
```bash
cd apps/studio-web && node --experimental-strip-types -e "
import('./e2e/registerFixture.ts').then(async (m) => {
  const result = await m.registerFixture();
  console.log(result);
});
"
```

Expected: 打印 `{ sessionId: '...', viewerToken: '...', wrongRoleToken: '...' }`,无异常抛出。若 Node 版本的 `--experimental-strip-types` 不可用,改用 `npx tsx e2e/registerFixture.ts`(需要临时加一行调用 `registerFixture().then(console.log)` 的 CLI 入口,验证后可以不保留在最终文件里,Task 11 会通过 Playwright 的 `import` 直接调用这个函数,不需要独立 CLI)。

- [ ] **Step 6: 类型检查确认无回归**

Run: `pnpm --filter studio-web run typecheck`
Expected: 无错误退出。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/package.json apps/studio-web/e2e/fixtures apps/studio-web/e2e/registerFixture.ts pnpm-lock.yaml
git commit -m "feat(studio-web): 跨多 chunk 合成点云 fixture 生成与真实链路注册脚本"
```

---

### Task 11: e2e —— 完整会话流程与截图基线

**Files:**
- Create: `apps/studio-web/e2e/session-viewer.spec.ts`

**Interfaces:**
- Consumes: Task 10 的 `registerFixture`
- Produces: 覆盖蓝图任务清单第 5 项"实现 Web 会话页和只读 3D 点云/轨迹 —— 截图 + e2e 测试"要求的自动化验证;是本计划的最终验收关卡。

**前置条件:** `docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build` 已启动整栈(postgres/minio/studio-api/asset-worker),`pnpm --filter studio-web run e2e` 会通过 `playwright.config.ts` 的 `webServer` 自动拉起 `pnpm run dev`。

- [ ] **Step 1: 写失败测试(RED)—— `apps/studio-web/e2e/session-viewer.spec.ts`**

```typescript
import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("session viewer", () => {
  test("renders point cloud and trajectory for an authorized viewer", async ({ page }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);

    await expect(page.getByTestId("session-top-bar")).toContainText(sessionId);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("区块加载:4/4", {
      timeout: 15_000,
    });

    await expect(page).toHaveScreenshot("session-viewer-loaded.png", {
      maxDiffPixelRatio: 0.05,
    });
  });

  test("blocks access for a token without a viewer role", async ({ page }) => {
    const { sessionId, wrongRoleToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${wrongRoleToken}`);

    await expect(page.getByTestId("session-error")).toBeVisible();
    await expect(page.getByTestId("scene-canvas")).not.toBeAttached();
  });

  test("blocks access when the URL has no token", async ({ page }) => {
    const { sessionId } = await registerFixture();

    await page.goto(`/session/${sessionId}`);

    await expect(page.getByRole("alert")).toContainText("无效的会话链接");
  });
});
```

- [ ] **Step 2: 运行测试确认失败(先看清真实报错,不要假设)**

Run: `pnpm --filter studio-web run e2e -- session-viewer`
Expected: 至少第一次运行时因为没有截图基线而 FAIL(`toHaveScreenshot` 报 "no baseline");也可能因为整栈未启动、fixture 注册失败等原因 FAIL——按实际报错逐一排查,不要跳过。

- [ ] **Step 3: 生成截图基线**

Run: `pnpm --filter studio-web run e2e -- session-viewer --update-snapshots`
Expected: 生成 `apps/studio-web/e2e/session-viewer.spec.ts-snapshots/session-viewer-loaded-chromium-*.png`。用肉眼打开这张图确认:确实能看到彩色点云与一条橙色轨迹折线,而不是空白画布或错误态截图——如果基线图本身是错的(比如截到了"点云正在处理中"的过渡状态),说明测试断言顺序有问题,回到 Step 1 调整等待条件,不要把一张错误的图当基线提交。

- [ ] **Step 4: 运行测试确认通过**

Run: `pnpm --filter studio-web run e2e -- session-viewer`
Expected: 3 个用例全部 PASS。

- [ ] **Step 5: 跑一遍全部 e2e(含 Task 2 的 spike 测试)确认无回归**

Run: `pnpm --filter studio-web run e2e`
Expected: 全部 PASS。

- [ ] **Step 6: 跑一遍完整 Vitest 套件与类型检查确认无回归**

Run: `pnpm --filter studio-web run test`
Expected: 全部 PASS。

Run: `pnpm --filter studio-web run typecheck`
Expected: 无错误退出。

Run: `pnpm run lint`(仓库根)
Expected: 无错误退出。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/e2e/session-viewer.spec.ts apps/studio-web/e2e/session-viewer.spec.ts-snapshots
git commit -m "test(studio-web): 完整会话流程 e2e 与截图基线"
```

---

## 完成后交给下一个计划的契约

- `apps/studio-web` 是可独立运行的会话只读浏览器:`pnpm --filter studio-web run dev` 启动开发服务器,`/session/{sessionId}?token=...` 是唯一入口约定。
- `point-cloud-runtime` 暴露的 `planOctree`/`loadChunk`/`buildOctreeGeometry`/`buildPointCloudOctree`/`loadPointCloudOctree` 是 M1 编辑工具(射线拾取、贴地落点)复用点云运行时的稳定接口——M1 若要在同一 `PointCloudOctree` 上做拾取,应复用这套构建产物,不要重新实现一遍加载逻辑。
- `session-shell` 的 `SessionShell`/`useSession`/`useManifest` 是 M1 新增编辑锁、草稿状态时的既有会话基础设施,新增的 `revision-store` 模块应该组合而不是绕开这些既有 hook。
- 后端升级到真实多级八叉树(独立的性能里程碑)时,只需要改 `buildOctreeGeometry`/`buildPointCloudOctree` 内部的节点构造方式(从"手工搭单层"改为"按需 lazy load 真实子节点"),`octreeAdapter.planOctree` 与上层调用方接口保持不变。
- 本计划完成、全部测试与 e2e 通过后,协调者(而非某个 SDD 任务)需要按仓库惯例更新 `docs/implementation-status.md`(新增 M0-4 章节:产出物、测试结果、交接契约)与 `README.md`(新增 `apps/studio-web` 的启动方式),参照 M0-3 完成后的更新方式——这一步依赖执行完成后的真实提交范围与测试计数,不适合在计划里预写。

---
