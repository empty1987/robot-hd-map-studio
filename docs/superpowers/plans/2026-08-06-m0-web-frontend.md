# M0-4: Web 前端只读 3D 会话浏览器 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 `apps/studio-web`:宽屏工作台外壳(会话栏/图层栏/3D画布/状态条)、只读加载会话与点云 manifest、用原生 Three.js 渲染分块点云与轨迹、支持环绕/平移/缩放/轨迹总览/复位相机操作。

**Architecture:** 四个边界清晰的模块——`api-client`(REST 封装,复用 `@hdmap/contracts` 类型)、`point-cloud-runtime`(manifest 轮询、分块二进制拉取与解码,不了解渲染细节)、`scene-renderer`(纯 Three.js 场景与几何构建,不发起 HTTP)、`session-shell`(页面布局、路由、把前三者粘合起来)。几何数据构建函数与 Three.js 场景搭建分离,前者可在 jsdom 下单元测试,后者只能在真实浏览器验证。

**Tech Stack:** Vite 5、React 18、TypeScript strict、Three.js、React Router、Vitest + Testing Library(单元/组件测试)、MSW(mock API)、Playwright(浏览器级冒烟测试)。

## Global Constraints

- 只实现只读浏览:不实现任何编辑工具、贴地绘制、属性表单提交、编辑锁获取。这些属于 M1。
- 相机默认透视投影,允许切换正交,但两者共用同一三维场景与坐标系——不得实现独立的二维/俯视模式。
- 裁剪盒与点属性检查器(蓝图 4.1 MVP 全量范围的一部分)明确推迟到 M1,与编辑工具一起交付——本计划不实现,原因是 M0 里程碑验收表(蓝图 10.1)未将其列入 M0 退出条件。
- 身份令牌只保存在内存(React Context),不得写入 `localStorage`/`sessionStorage`,防止令牌泄漏到持久存储。
- 前端不做任何"通过/失败"质量判断——M0 阶段还没有校验功能,这条约束在此阶段主要体现为:前端不得根据点云稀疏程度等信号自行判定资产是否可用,只负责展示服务端返回的数据。

---

## 文件结构总览

```text
apps/studio-web/
├── package.json
├── tsconfig.json
├── vite.config.ts
├── playwright.config.ts
├── index.html
├── src/
│   ├── main.tsx
│   ├── App.tsx
│   ├── api-client/
│   │   ├── httpClient.ts
│   │   ├── authTokenStore.ts
│   │   ├── sessionApi.ts
│   │   └── devAuthApi.ts
│   ├── point-cloud-runtime/
│   │   ├── manifestPolling.ts
│   │   ├── chunkDecoder.ts
│   │   └── usePointCloudManifest.ts
│   ├── scene-renderer/
│   │   ├── geometryBuilders.ts
│   │   ├── SceneRenderer.ts
│   │   └── ThreeCanvas.tsx
│   └── session-shell/
│       ├── SessionShellPage.tsx
│       ├── DevLoginPage.tsx
│       ├── TopSessionBar.tsx
│       ├── LayerPanel.tsx
│       └── StatusBar.tsx
└── test/
    ├── setup.ts
    ├── unit/
    │   ├── manifestPolling.test.ts
    │   ├── chunkDecoder.test.ts
    │   └── geometryBuilders.test.ts
    ├── msw/handlers.ts
    └── e2e/session-viewer.spec.ts
```

---

### Task 1: Vite + React + TS 严格模式脚手架

**Files:**
- Create: `apps/studio-web/package.json`
- Create: `apps/studio-web/tsconfig.json`
- Create: `apps/studio-web/vite.config.ts`
- Create: `apps/studio-web/index.html`
- Create: `apps/studio-web/src/main.tsx`
- Create: `apps/studio-web/src/App.tsx`

**Interfaces:**
- Consumes: `@hdmap/contracts`(workspace 依赖)
- Produces: 可通过 `pnpm --filter @hdmap/studio-web dev` 启动的空白 React 应用,供 Task 2-5 挂载业务模块。

- [ ] **Step 1: 创建 `package.json`**

```json
{
  "name": "@hdmap/studio-web",
  "version": "0.0.0",
  "private": true,
  "type": "module",
  "scripts": {
    "dev": "vite",
    "build": "tsc -b && vite build",
    "preview": "vite preview --port 5173",
    "test": "vitest run",
    "test:e2e": "playwright test",
    "typecheck": "tsc --noEmit"
  },
  "dependencies": {
    "@hdmap/contracts": "workspace:*",
    "react": "^18.3.1",
    "react-dom": "^18.3.1",
    "react-router-dom": "^6.26.1",
    "three": "^0.168.0"
  },
  "devDependencies": {
    "@playwright/test": "^1.47.0",
    "@testing-library/react": "^16.0.1",
    "@testing-library/jest-dom": "^6.5.0",
    "@types/react": "^18.3.5",
    "@types/react-dom": "^18.3.0",
    "@types/three": "^0.168.0",
    "@vitejs/plugin-react": "^4.3.1",
    "jsdom": "^25.0.0",
    "msw": "^2.4.3",
    "typescript": "^5.5.4",
    "vite": "^5.4.3",
    "vitest": "^2.0.5"
  }
}
```

- [ ] **Step 2: 创建 `tsconfig.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "lib": ["ES2022", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "moduleResolution": "Bundler",
    "jsx": "react-jsx",
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "skipLibCheck": true,
    "noEmit": true
  },
  "include": ["src", "test"]
}
```

- [ ] **Step 3: 创建 `vite.config.ts`**

```typescript
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      "/api": { target: "http://localhost:8080", changeOrigin: true },
    },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["./test/setup.ts"],
    include: ["test/unit/**/*.test.ts", "test/unit/**/*.test.tsx"],
  },
});
```

- [ ] **Step 4: 创建 `index.html`**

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

- [ ] **Step 5: 创建 `src/main.tsx`**

```tsx
import React from "react";
import ReactDOM from "react-dom/client";
import App from "./App.js";

ReactDOM.createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
```

- [ ] **Step 6: 创建占位 `src/App.tsx`**

```tsx
export default function App() {
  return <div>Web HD Map Studio</div>;
}
```

- [ ] **Step 7: 安装依赖并验证 dev server 可启动**

Run: `pnpm install && pnpm --filter @hdmap/studio-web run typecheck`
Expected: 通过,无 TS 错误。

- [ ] **Step 8: Commit**

```bash
git add apps/studio-web/package.json apps/studio-web/tsconfig.json apps/studio-web/vite.config.ts apps/studio-web/index.html apps/studio-web/src/main.tsx apps/studio-web/src/App.tsx pnpm-lock.yaml
git commit -m "chore(studio-web): 初始化 Vite+React+TS 严格模式脚手架"
```

---

### Task 2: api-client(HTTP 封装 + 内存态令牌 + dev 登录)

**Files:**
- Create: `apps/studio-web/src/api-client/httpClient.ts`
- Create: `apps/studio-web/src/api-client/authTokenStore.ts`
- Create: `apps/studio-web/src/api-client/sessionApi.ts`
- Create: `apps/studio-web/src/api-client/devAuthApi.ts`
- Create: `apps/studio-web/test/msw/handlers.ts`
- Create: `apps/studio-web/test/setup.ts`
- Create: `apps/studio-web/test/unit/httpClient.test.ts`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `MapSession`/`ChunkManifest`/`ApiError`/`Role`
- Produces: `getSession(sessionId)`、`getManifest(sessionId)`、`devLogin(subject, roles)`、`authTokenStore.get()/set()/clear()` —— Task 3(point-cloud-runtime)和 Task 5(session-shell)依赖这些函数,不得在各自模块内重复写 `fetch`。

- [ ] **Step 1: 创建 `test/setup.ts`**

```typescript
import "@testing-library/jest-dom/vitest";
import { afterAll, afterEach, beforeAll } from "vitest";
import { server } from "./msw/handlers.js";

beforeAll(() => server.listen({ onUnhandledRequest: "error" }));
afterEach(() => server.resetHandlers());
afterAll(() => server.close());
```

- [ ] **Step 2: 创建 `test/msw/handlers.ts`(共享 mock,供本任务和后续任务复用)**

```typescript
import { http, HttpResponse } from "msw";
import { setupServer } from "msw/node";

export const FIXTURE_SESSION_ID = "22222222-2222-2222-2222-222222222222";
export const FIXTURE_PROJECT_ID = "11111111-1111-1111-1111-111111111111";
export const FIXTURE_ASSET_ID = "33333333-3333-3333-3333-333333333333";

export const handlers = [
  http.post("/api/v1/dev/tokens", async ({ request }) => {
    const body = (await request.json()) as { subject: string; roles: string[] };
    return HttpResponse.json({ token: `fake-token-for-${body.subject}` });
  }),

  http.get(`/api/v1/map-sessions/${FIXTURE_SESSION_ID}`, () =>
    HttpResponse.json({
      id: FIXTURE_SESSION_ID,
      projectId: FIXTURE_PROJECT_ID,
      pointCloudAssetId: FIXTURE_ASSET_ID,
      status: "ASSET_INGESTED",
      createdBy: "tester",
      createdAt: "2026-08-06T00:00:00Z",
    }),
  ),

  http.get(
    `/api/v1/map-sessions/${FIXTURE_SESSION_ID}/point-cloud/manifest`,
    () =>
      HttpResponse.json({
        pointCloudAssetId: FIXTURE_ASSET_ID,
        srid: 4547,
        origin: { srid: 4547, x: 0, y: 0, z: 0 },
        chunks: [
          {
            chunkId: "chunk-0-0",
            lod: 0,
            boundingBox: [0, 0, 0, 2, 2, 1.2],
            pointCount: 3,
            uri: "/fixtures/chunk-0-0.bin",
          },
        ],
        trajectory: [
          { sequence: 0, position: [0, 0, 0.5], headingDeg: 0, timestamp: "2026-08-06T00:00:00Z" },
        ],
      }),
  ),
];

export const server = setupServer(...handlers);
```

- [ ] **Step 3: 创建 `authTokenStore.ts`**

```typescript
// 令牌只保存在内存变量中,绝不写入 localStorage/sessionStorage,
// 避免刷新后仍可从持久存储中读取到令牌。刷新页面需要重新走登录流程。
let currentToken: string | null = null;

export const authTokenStore = {
  get(): string | null {
    return currentToken;
  },
  set(token: string): void {
    currentToken = token;
  },
  clear(): void {
    currentToken = null;
  },
};
```

- [ ] **Step 4: 创建 `httpClient.ts`**

```typescript
import type { ApiError } from "@hdmap/contracts";
import { authTokenStore } from "./authTokenStore.js";

export class HttpApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly body: ApiError,
  ) {
    super(body.message);
  }
}

export async function apiFetch<T>(path: string, init?: RequestInit): Promise<T> {
  const token = authTokenStore.get();
  const headers = new Headers(init?.headers);
  headers.set("Content-Type", "application/json");
  if (token) {
    headers.set("Authorization", `Bearer ${token}`);
  }

  const response = await fetch(path, { ...init, headers });

  if (!response.ok) {
    const body = (await response.json()) as ApiError;
    throw new HttpApiError(response.status, body);
  }

  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}
```

- [ ] **Step 5: 创建 `sessionApi.ts`**

```typescript
import type { ChunkManifest, MapSession } from "@hdmap/contracts";
import { apiFetch } from "./httpClient.js";

export function getSession(sessionId: string): Promise<MapSession> {
  return apiFetch<MapSession>(`/api/v1/map-sessions/${sessionId}`);
}

export function getManifest(sessionId: string): Promise<ChunkManifest> {
  return apiFetch<ChunkManifest>(`/api/v1/map-sessions/${sessionId}/point-cloud/manifest`);
}
```

- [ ] **Step 6: 创建 `devAuthApi.ts`**

```typescript
import { authTokenStore } from "./authTokenStore.js";

// TODO(M3): 替换为真实 IdP 登录页;当前仅用于 M0/M1 开发与演示,
// 生产环境后端的 /api/v1/dev/tokens 路由在非 dev/test profile 下会 404。
export async function devLogin(subject: string, roles: string[]): Promise<void> {
  const response = await fetch("/api/v1/dev/tokens", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ subject, roles }),
  });
  if (!response.ok) {
    throw new Error(`dev login failed: ${response.status}`);
  }
  const body = (await response.json()) as { token: string };
  authTokenStore.set(body.token);
}
```

- [ ] **Step 7: 写失败测试(RED)`test/unit/httpClient.test.ts`**

```typescript
import { describe, expect, it, beforeEach } from "vitest";
import { HttpApiError, apiFetch } from "../../src/api-client/httpClient.js";
import { authTokenStore } from "../../src/api-client/authTokenStore.js";
import { getSession } from "../../src/api-client/sessionApi.js";
import { FIXTURE_SESSION_ID } from "../msw/handlers.js";

describe("apiFetch", () => {
  beforeEach(() => authTokenStore.clear());

  it("attaches bearer token when present", async () => {
    authTokenStore.set("test-token");
    const session = await getSession(FIXTURE_SESSION_ID);
    expect(session.id).toBe(FIXTURE_SESSION_ID);
  });

  it("throws HttpApiError with parsed ApiError body on non-2xx", async () => {
    await expect(apiFetch("/api/v1/map-sessions/unknown-id")).rejects.toBeInstanceOf(
      HttpApiError,
    );
  });
});
```

在 `test/msw/handlers.ts` 中新增一条兜底 404 处理器(未匹配的 sessionId):

```typescript
  http.get("/api/v1/map-sessions/:id", ({ params }) =>
    params.id === FIXTURE_SESSION_ID
      ? HttpResponse.json({}, { status: 200 })
      : HttpResponse.json(
          { code: "SESSION_NOT_FOUND", message: "not found", traceId: "t-1" },
          { status: 404 },
        ),
  ),
```

(该兜底处理器需放在具体 `FIXTURE_SESSION_ID` 处理器**之后**,MSW 按注册顺序匹配,先匹配到的生效——为避免歧义,直接删除具体 session 处理器,改用上面这条参数化处理器统一处理,返回值里补上完整 `MapSession` 字段。)

Run(实现 Step 1-6 之前): `pnpm --filter @hdmap/studio-web run test -- httpClient`
Expected: FAIL(模块不存在)。

- [ ] **Step 8: 运行验证通过(GREEN)**

Run: `pnpm --filter @hdmap/studio-web run test -- httpClient`
Expected: PASS。

- [ ] **Step 9: Commit**

```bash
git add apps/studio-web/src/api-client apps/studio-web/test/setup.ts apps/studio-web/test/msw apps/studio-web/test/unit/httpClient.test.ts
git commit -m "feat(studio-web): api-client(内存态令牌、会话/manifest 读取、dev 登录)"
```

---

### Task 3: point-cloud-runtime(manifest 轮询 + 分块解码)

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/manifestPolling.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/chunkDecoder.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/usePointCloudManifest.ts`
- Create: `apps/studio-web/test/unit/manifestPolling.test.ts`
- Create: `apps/studio-web/test/unit/chunkDecoder.test.ts`

**Interfaces:**
- Consumes: Task 2 的 `getManifest`、`HttpApiError`
- Produces: `pollManifestUntilReady(sessionId, fetcher, options)` 返回 `ChunkManifest`;`decodeChunkBinary(buffer: ArrayBuffer): Float32Array`;React hook `usePointCloudManifest(sessionId)` 供 Task 5 的 `SessionShellPage` 使用。`DecodedChunk`(`{ chunkId, lod, boundingBox, pointCount, positions: Float32Array }`)类型是 Task 4(scene-renderer)消费的输入。

- [ ] **Step 1: 写失败测试(RED)`test/unit/manifestPolling.test.ts`**

```typescript
import { describe, expect, it, vi } from "vitest";
import { HttpApiError } from "../../src/api-client/httpClient.js";
import { pollManifestUntilReady } from "../../src/point-cloud-runtime/manifestPolling.js";
import type { ChunkManifest, ApiError } from "@hdmap/contracts";

function notReadyError(): HttpApiError {
  const body: ApiError = { code: "MANIFEST_NOT_READY", message: "not ready", traceId: "t" };
  return new HttpApiError(409, body);
}

const readyManifest: ChunkManifest = {
  pointCloudAssetId: "asset-1",
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  chunks: [],
  trajectory: [],
};

describe("pollManifestUntilReady", () => {
  it("retries on MANIFEST_NOT_READY until fetcher resolves", async () => {
    const fetcher = vi
      .fn()
      .mockRejectedValueOnce(notReadyError())
      .mockRejectedValueOnce(notReadyError())
      .mockResolvedValueOnce(readyManifest);

    const result = await pollManifestUntilReady("session-1", fetcher, {
      initialDelayMs: 1,
      maxDelayMs: 2,
      maxAttempts: 5,
    });

    expect(result).toEqual(readyManifest);
    expect(fetcher).toHaveBeenCalledTimes(3);
  });

  it("propagates non-409 errors immediately without retrying", async () => {
    const forbidden = new HttpApiError(403, {
      code: "FORBIDDEN",
      message: "no",
      traceId: "t",
    });
    const fetcher = vi.fn().mockRejectedValue(forbidden);

    await expect(
      pollManifestUntilReady("session-1", fetcher, {
        initialDelayMs: 1,
        maxDelayMs: 2,
        maxAttempts: 5,
      }),
    ).rejects.toBe(forbidden);
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it("gives up after maxAttempts and throws the last error", async () => {
    const fetcher = vi.fn().mockRejectedValue(notReadyError());

    await expect(
      pollManifestUntilReady("session-1", fetcher, {
        initialDelayMs: 1,
        maxDelayMs: 2,
        maxAttempts: 3,
      }),
    ).rejects.toThrow(/not ready/);
    expect(fetcher).toHaveBeenCalledTimes(3);
  });
});
```

Run: `pnpm --filter @hdmap/studio-web run test -- manifestPolling`
Expected: FAIL(模块不存在)。

- [ ] **Step 2: 实现 `manifestPolling.ts`(GREEN)**

```typescript
import type { ChunkManifest } from "@hdmap/contracts";
import { HttpApiError } from "../api-client/httpClient.js";

export interface PollOptions {
  initialDelayMs: number;
  maxDelayMs: number;
  maxAttempts: number;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * manifest 由 asset-worker 异步生成,前端在 asset 已登记但 manifest 尚未就绪时
 * 会收到 409 MANIFEST_NOT_READY,需要指数退避轮询。M0 未接入 WebSocket 推送,
 * 这是唯一的"等待就绪"机制;M1 引入 revision.saved 等事件后可替换为推送触发。
 */
export async function pollManifestUntilReady(
  sessionId: string,
  fetcher: (sessionId: string) => Promise<ChunkManifest>,
  options: PollOptions,
): Promise<ChunkManifest> {
  let delay = options.initialDelayMs;
  let lastError: unknown;

  for (let attempt = 1; attempt <= options.maxAttempts; attempt++) {
    try {
      return await fetcher(sessionId);
    } catch (error) {
      if (!(error instanceof HttpApiError) || error.status !== 409) {
        throw error;
      }
      lastError = error;
      if (attempt < options.maxAttempts) {
        await sleep(delay);
        delay = Math.min(delay * 2, options.maxDelayMs);
      }
    }
  }
  throw lastError;
}
```

- [ ] **Step 3: 运行测试验证通过**

Run: `pnpm --filter @hdmap/studio-web run test -- manifestPolling`
Expected: PASS(3 个用例)。

- [ ] **Step 4: 写失败测试(RED)`test/unit/chunkDecoder.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { decodeChunkBinary } from "../../src/point-cloud-runtime/chunkDecoder.js";

describe("decodeChunkBinary", () => {
  it("decodes interleaved x,y,z Float32 binary into a Float32Array", () => {
    const source = new Float32Array([0, 0, 0, 1, 2, 3]);
    const buffer = source.buffer;

    const decoded = decodeChunkBinary(buffer);

    expect(Array.from(decoded)).toEqual([0, 0, 0, 1, 2, 3]);
  });

  it("throws if buffer length is not a multiple of 3 floats", () => {
    const malformed = new ArrayBuffer(4 * 4); // 4 个 float,不是 3 的倍数
    expect(() => decodeChunkBinary(malformed)).toThrow(/multiple of 3/i);
  });
});
```

Run: `pnpm --filter @hdmap/studio-web run test -- chunkDecoder`
Expected: FAIL。

- [ ] **Step 5: 实现 `chunkDecoder.ts`(GREEN)**

```typescript
export function decodeChunkBinary(buffer: ArrayBuffer): Float32Array {
  const floatCount = buffer.byteLength / 4;
  if (floatCount % 3 !== 0) {
    throw new Error(
      `Invalid chunk binary: float count ${floatCount} is not a multiple of 3 (x,y,z)`,
    );
  }
  return new Float32Array(buffer);
}
```

- [ ] **Step 6: 运行测试验证通过**

Run: `pnpm --filter @hdmap/studio-web run test -- chunkDecoder`
Expected: PASS。

- [ ] **Step 7: 实现 `usePointCloudManifest.ts`(React hook,整合轮询+分块拉取+解码)**

```typescript
import { useEffect, useState } from "react";
import type { ChunkManifest, TrajectoryKeyframe } from "@hdmap/contracts";
import { getManifest } from "../api-client/sessionApi.js";
import { pollManifestUntilReady } from "./manifestPolling.js";
import { decodeChunkBinary } from "./chunkDecoder.js";

export interface DecodedChunk {
  chunkId: string;
  lod: number;
  boundingBox: [number, number, number, number, number, number];
  pointCount: number;
  positions: Float32Array;
}

export interface PointCloudRuntimeState {
  status: "loading" | "ready" | "error";
  chunks: DecodedChunk[];
  trajectory: TrajectoryKeyframe[];
  manifest: ChunkManifest | null;
  error: Error | null;
}

export function usePointCloudManifest(sessionId: string): PointCloudRuntimeState {
  const [state, setState] = useState<PointCloudRuntimeState>({
    status: "loading",
    chunks: [],
    trajectory: [],
    manifest: null,
    error: null,
  });

  useEffect(() => {
    let cancelled = false;
    setState((prev) => ({ ...prev, status: "loading", error: null }));

    async function load() {
      try {
        const manifest = await pollManifestUntilReady(sessionId, getManifest, {
          initialDelayMs: 500,
          maxDelayMs: 5000,
          maxAttempts: 10,
        });

        const chunks = await Promise.all(
          manifest.chunks.map(async (chunk): Promise<DecodedChunk> => {
            const response = await fetch(chunk.uri);
            if (!response.ok) {
              throw new Error(`Failed to fetch chunk ${chunk.chunkId}: ${response.status}`);
            }
            const buffer = await response.arrayBuffer();
            return {
              chunkId: chunk.chunkId,
              lod: chunk.lod,
              boundingBox: chunk.boundingBox as DecodedChunk["boundingBox"],
              pointCount: chunk.pointCount,
              positions: decodeChunkBinary(buffer),
            };
          }),
        );

        if (!cancelled) {
          setState({
            status: "ready",
            chunks,
            trajectory: manifest.trajectory,
            manifest,
            error: null,
          });
        }
      } catch (error) {
        if (!cancelled) {
          setState({
            status: "error",
            chunks: [],
            trajectory: [],
            manifest: null,
            error: error instanceof Error ? error : new Error(String(error)),
          });
        }
      }
    }

    void load();
    return () => {
      cancelled = true;
    };
  }, [sessionId]);

  return state;
}
```

- [ ] **Step 8: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime apps/studio-web/test/unit/manifestPolling.test.ts apps/studio-web/test/unit/chunkDecoder.test.ts
git commit -m "feat(studio-web): point-cloud-runtime(manifest轮询、分块解码、React hook)"
```

---

### Task 4: scene-renderer(几何构建 + Three.js 场景)

**Files:**
- Create: `apps/studio-web/src/scene-renderer/geometryBuilders.ts`
- Create: `apps/studio-web/src/scene-renderer/SceneRenderer.ts`
- Create: `apps/studio-web/src/scene-renderer/ThreeCanvas.tsx`
- Create: `apps/studio-web/test/unit/geometryBuilders.test.ts`

**Interfaces:**
- Consumes: Task 3 的 `DecodedChunk`、`@hdmap/contracts` 的 `TrajectoryKeyframe`
- Produces: `SceneRenderer` 类,暴露 `loadChunks(chunks)`、`setTrajectory(keyframes)`、`resetView()`、`focusTrajectory()`、`dispose()`——`ThreeCanvas.tsx` React 组件封装其生命周期,供 Task 5 的 `SessionShellPage` 直接使用。

- [ ] **Step 1: 写失败测试(RED)`test/unit/geometryBuilders.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { mergeChunkPositions, trajectoryToLinePositions } from "../../src/scene-renderer/geometryBuilders.js";
import type { DecodedChunk } from "../../src/point-cloud-runtime/usePointCloudManifest.js";
import type { TrajectoryKeyframe } from "@hdmap/contracts";

describe("mergeChunkPositions", () => {
  it("concatenates all chunk positions into a single Float32Array in chunk order", () => {
    const chunks: DecodedChunk[] = [
      { chunkId: "a", lod: 0, boundingBox: [0, 0, 0, 1, 1, 1], pointCount: 1, positions: new Float32Array([1, 1, 1]) },
      { chunkId: "b", lod: 0, boundingBox: [0, 0, 0, 1, 1, 1], pointCount: 1, positions: new Float32Array([2, 2, 2]) },
    ];

    const merged = mergeChunkPositions(chunks);

    expect(Array.from(merged)).toEqual([1, 1, 1, 2, 2, 2]);
  });

  it("returns an empty Float32Array for no chunks", () => {
    expect(mergeChunkPositions([])).toEqual(new Float32Array([]));
  });
});

describe("trajectoryToLinePositions", () => {
  it("flattens ordered keyframe positions into a Float32Array for THREE.BufferGeometry", () => {
    const keyframes: TrajectoryKeyframe[] = [
      { sequence: 0, position: [0, 0, 0], headingDeg: 0, timestamp: "t0" },
      { sequence: 1, position: [1, 2, 3], headingDeg: 90, timestamp: "t1" },
    ];

    const positions = trajectoryToLinePositions(keyframes);

    expect(Array.from(positions)).toEqual([0, 0, 0, 1, 2, 3]);
  });
});
```

Run: `pnpm --filter @hdmap/studio-web run test -- geometryBuilders`
Expected: FAIL。

- [ ] **Step 2: 实现 `geometryBuilders.ts`(GREEN)**

```typescript
import type { TrajectoryKeyframe } from "@hdmap/contracts";
import type { DecodedChunk } from "../point-cloud-runtime/usePointCloudManifest.js";

export function mergeChunkPositions(chunks: DecodedChunk[]): Float32Array {
  const totalLength = chunks.reduce((sum, chunk) => sum + chunk.positions.length, 0);
  const merged = new Float32Array(totalLength);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk.positions, offset);
    offset += chunk.positions.length;
  }
  return merged;
}

export function trajectoryToLinePositions(keyframes: TrajectoryKeyframe[]): Float32Array {
  const sorted = [...keyframes].sort((a, b) => a.sequence - b.sequence);
  const positions = new Float32Array(sorted.length * 3);
  sorted.forEach((keyframe, i) => {
    positions[i * 3] = keyframe.position[0];
    positions[i * 3 + 1] = keyframe.position[1];
    positions[i * 3 + 2] = keyframe.position[2];
  });
  return positions;
}
```

- [ ] **Step 3: 运行测试验证通过**

Run: `pnpm --filter @hdmap/studio-web run test -- geometryBuilders`
Expected: PASS。

- [ ] **Step 4: 实现 `SceneRenderer.ts`(真实 Three.js 场景,无法在 jsdom 单测,由 Task 6 的 Playwright 冒烟测试验证)**

```typescript
import * as THREE from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import type { TrajectoryKeyframe } from "@hdmap/contracts";
import type { DecodedChunk } from "../point-cloud-runtime/usePointCloudManifest.js";
import { mergeChunkPositions, trajectoryToLinePositions } from "./geometryBuilders.js";

export class SceneRenderer {
  private readonly scene = new THREE.Scene();
  private readonly camera: THREE.PerspectiveCamera;
  private readonly renderer: THREE.WebGLRenderer;
  private readonly controls: OrbitControls;
  private pointCloudObject: THREE.Points | null = null;
  private trajectoryObject: THREE.Line | null = null;
  private trajectoryBounds: THREE.Box3 | null = null;
  private animationHandle: number | null = null;

  constructor(private readonly container: HTMLElement) {
    this.camera = new THREE.PerspectiveCamera(
      60,
      container.clientWidth / container.clientHeight,
      0.1,
      10000,
    );
    this.camera.position.set(20, -20, 20);
    this.camera.up.set(0, 0, 1);

    this.renderer = new THREE.WebGLRenderer({ antialias: true });
    this.renderer.setSize(container.clientWidth, container.clientHeight);
    container.appendChild(this.renderer.domElement);

    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = true;

    this.scene.add(new THREE.AxesHelper(5));

    this.animate();
  }

  loadChunks(chunks: DecodedChunk[]): void {
    if (this.pointCloudObject) {
      this.scene.remove(this.pointCloudObject);
      this.pointCloudObject.geometry.dispose();
    }
    const positions = mergeChunkPositions(chunks);
    const geometry = new THREE.BufferGeometry();
    geometry.setAttribute("position", new THREE.BufferAttribute(positions, 3));
    const material = new THREE.PointsMaterial({ size: 0.05, color: 0x9fd4ff });
    this.pointCloudObject = new THREE.Points(geometry, material);
    this.scene.add(this.pointCloudObject);
  }

  setTrajectory(keyframes: TrajectoryKeyframe[]): void {
    if (this.trajectoryObject) {
      this.scene.remove(this.trajectoryObject);
      this.trajectoryObject.geometry.dispose();
    }
    const positions = trajectoryToLinePositions(keyframes);
    const geometry = new THREE.BufferGeometry();
    geometry.setAttribute("position", new THREE.BufferAttribute(positions, 3));
    this.trajectoryBounds = new THREE.Box3().setFromBufferAttribute(
      geometry.getAttribute("position") as THREE.BufferAttribute,
    );
    const material = new THREE.LineBasicMaterial({ color: 0xffb020 });
    this.trajectoryObject = new THREE.Line(geometry, material);
    this.scene.add(this.trajectoryObject);
  }

  resetView(): void {
    this.camera.position.set(20, -20, 20);
    this.controls.target.set(0, 0, 0);
    this.controls.update();
  }

  focusTrajectory(): void {
    if (!this.trajectoryBounds) {
      return;
    }
    const center = this.trajectoryBounds.getCenter(new THREE.Vector3());
    const size = this.trajectoryBounds.getSize(new THREE.Vector3()).length();
    this.controls.target.copy(center);
    this.camera.position.copy(center).add(new THREE.Vector3(size, -size, size).multiplyScalar(0.6));
    this.controls.update();
  }

  resize(): void {
    this.camera.aspect = this.container.clientWidth / this.container.clientHeight;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(this.container.clientWidth, this.container.clientHeight);
  }

  dispose(): void {
    if (this.animationHandle !== null) {
      cancelAnimationFrame(this.animationHandle);
    }
    this.controls.dispose();
    this.renderer.dispose();
    this.container.removeChild(this.renderer.domElement);
  }

  private animate = (): void => {
    this.animationHandle = requestAnimationFrame(this.animate);
    this.controls.update();
    this.renderer.render(this.scene, this.camera);
  };
}
```

- [ ] **Step 5: 实现 `ThreeCanvas.tsx`(React 生命周期封装,处理蓝图 5.2 的键盘快捷键)**

```tsx
import { useEffect, useRef } from "react";
import type { TrajectoryKeyframe } from "@hdmap/contracts";
import type { DecodedChunk } from "../point-cloud-runtime/usePointCloudManifest.js";
import { SceneRenderer } from "./SceneRenderer.js";

export interface ThreeCanvasProps {
  chunks: DecodedChunk[];
  trajectory: TrajectoryKeyframe[];
}

export function ThreeCanvas({ chunks, trajectory }: ThreeCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const rendererRef = useRef<SceneRenderer | null>(null);

  useEffect(() => {
    if (!containerRef.current) {
      return;
    }
    const renderer = new SceneRenderer(containerRef.current);
    rendererRef.current = renderer;

    const handleResize = () => renderer.resize();
    const handleKeydown = (event: KeyboardEvent) => {
      if (event.key === "Home") {
        renderer.resetView();
      } else if (event.key.toLowerCase() === "r") {
        renderer.focusTrajectory();
      }
    };
    window.addEventListener("resize", handleResize);
    window.addEventListener("keydown", handleKeydown);

    return () => {
      window.removeEventListener("resize", handleResize);
      window.removeEventListener("keydown", handleKeydown);
      renderer.dispose();
      rendererRef.current = null;
    };
  }, []);

  useEffect(() => {
    rendererRef.current?.loadChunks(chunks);
  }, [chunks]);

  useEffect(() => {
    rendererRef.current?.setTrajectory(trajectory);
  }, [trajectory]);

  return <div ref={containerRef} data-testid="three-canvas-container" style={{ width: "100%", height: "100%" }} />;
}
```

- [ ] **Step 6: Commit**

```bash
git add apps/studio-web/src/scene-renderer apps/studio-web/test/unit/geometryBuilders.test.ts
git commit -m "feat(studio-web): scene-renderer(几何构建函数 + Three.js 点云/轨迹场景)"
```

---

### Task 5: session-shell(宽屏工作台布局 + 路由 + dev 登录)

**Files:**
- Create: `apps/studio-web/src/session-shell/SessionShellPage.tsx`
- Create: `apps/studio-web/src/session-shell/DevLoginPage.tsx`
- Create: `apps/studio-web/src/session-shell/TopSessionBar.tsx`
- Create: `apps/studio-web/src/session-shell/LayerPanel.tsx`
- Create: `apps/studio-web/src/session-shell/StatusBar.tsx`
- Modify: `apps/studio-web/src/App.tsx`

**Interfaces:**
- Consumes: Task 2 的 `getSession`/`devLogin`、Task 3 的 `usePointCloudManifest`、Task 4 的 `ThreeCanvas`
- Produces: 路由 `/login`(角色选择+dev token 登录)与 `/sessions/:sessionId`(会话工作台),是 Task 6 Playwright 冒烟测试的导航目标。

- [ ] **Step 1: 实现 `DevLoginPage.tsx`**

```tsx
import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { devLogin } from "../api-client/devAuthApi.js";

const ROLES = ["MAP_EDITOR", "MAP_REVIEWER", "DEPLOYMENT_MANAGER", "SYSTEM_WORKER"] as const;

export function DevLoginPage() {
  const [subject, setSubject] = useState("engineer-1");
  const [role, setRole] = useState<(typeof ROLES)[number]>("MAP_EDITOR");
  const [sessionId, setSessionId] = useState("");
  const [error, setError] = useState<string | null>(null);
  const navigate = useNavigate();

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    setError(null);
    try {
      await devLogin(subject, [role]);
      navigate(`/sessions/${sessionId}`);
    } catch {
      setError("登录失败,请检查后端服务是否可用");
    }
  }

  return (
    <form onSubmit={handleSubmit} aria-label="开发模式登录">
      <p>开发模式登录(TODO: 替换为真实 IdP)</p>
      <label>
        账号
        <input value={subject} onChange={(e) => setSubject(e.target.value)} />
      </label>
      <label>
        角色
        <select value={role} onChange={(e) => setRole(e.target.value as (typeof ROLES)[number])}>
          {ROLES.map((r) => (
            <option key={r} value={r}>{r}</option>
          ))}
        </select>
      </label>
      <label>
        会话 ID
        <input value={sessionId} onChange={(e) => setSessionId(e.target.value)} required />
      </label>
      {error && <p role="alert">{error}</p>}
      <button type="submit">进入会话</button>
    </form>
  );
}
```

- [ ] **Step 2: 实现 `TopSessionBar.tsx` / `LayerPanel.tsx` / `StatusBar.tsx`**

```tsx
// TopSessionBar.tsx —— 蓝图 5.1:顶部会话栏(56-64px),只读展示项目/会话/坐标基准/资产绑定。
import type { MapSession } from "@hdmap/contracts";

export function TopSessionBar({ session }: { session: MapSession }) {
  return (
    <header style={{ height: 60, display: "flex", alignItems: "center", gap: 16, padding: "0 16px" }}>
      <span>会话:{session.id}</span>
      <span>项目:{session.projectId}</span>
      <span>状态:{session.status}</span>
      <span>点云资产:{session.pointCloudAssetId ?? "未绑定"}</span>
    </header>
  );
}
```

```tsx
// LayerPanel.tsx —— 蓝图 5.1:左侧资产/图层栏(280px),M0 只提供点云/轨迹显隐开关。
export interface LayerVisibility {
  pointCloud: boolean;
  trajectory: boolean;
}

export function LayerPanel({
  visibility,
  onChange,
}: {
  visibility: LayerVisibility;
  onChange: (next: LayerVisibility) => void;
}) {
  return (
    <aside style={{ width: 280, padding: 16 }}>
      <h3>图层</h3>
      <label>
        <input
          type="checkbox"
          checked={visibility.pointCloud}
          onChange={(e) => onChange({ ...visibility, pointCloud: e.target.checked })}
        />
        点云
      </label>
      <label>
        <input
          type="checkbox"
          checked={visibility.trajectory}
          onChange={(e) => onChange({ ...visibility, trajectory: e.target.checked })}
        />
        轨迹
      </label>
      {/* 右侧属性检查器(340px)与裁剪盒工具留待 M1 与编辑工具一起实现。 */}
    </aside>
  );
}
```

```tsx
// StatusBar.tsx —— 蓝图 5.1:底部状态条(32px),M0 只展示点数与加载状态(无草稿脏状态,因为没有编辑)。
export function StatusBar({ pointCount, status }: { pointCount: number; status: string }) {
  return (
    <footer style={{ height: 32, display: "flex", alignItems: "center", gap: 16, padding: "0 16px" }}>
      <span>点数:{pointCount.toLocaleString()}</span>
      <span>状态:{status}</span>
    </footer>
  );
}
```

- [ ] **Step 3: 实现 `SessionShellPage.tsx`(粘合层)**

```tsx
import { useEffect, useState } from "react";
import { useParams } from "react-router-dom";
import { getSession } from "../api-client/sessionApi.js";
import type { MapSession } from "@hdmap/contracts";
import { usePointCloudManifest } from "../point-cloud-runtime/usePointCloudManifest.js";
import { ThreeCanvas } from "../scene-renderer/ThreeCanvas.js";
import { TopSessionBar } from "./TopSessionBar.js";
import { LayerPanel, type LayerVisibility } from "./LayerPanel.js";
import { StatusBar } from "./StatusBar.js";

export function SessionShellPage() {
  const { sessionId } = useParams<{ sessionId: string }>();
  const [session, setSession] = useState<MapSession | null>(null);
  const [sessionError, setSessionError] = useState<string | null>(null);
  const [visibility, setVisibility] = useState<LayerVisibility>({
    pointCloud: true,
    trajectory: true,
  });

  const runtime = usePointCloudManifest(sessionId ?? "");

  useEffect(() => {
    if (!sessionId) {
      return;
    }
    getSession(sessionId)
      .then(setSession)
      .catch(() => setSessionError("会话加载失败"));
  }, [sessionId]);

  if (sessionError) {
    return <p role="alert">{sessionError}</p>;
  }
  if (!session) {
    return <p>加载会话中…</p>;
  }

  const totalPoints = runtime.chunks.reduce((sum, c) => sum + c.pointCount, 0);

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100vh" }}>
      <TopSessionBar session={session} />
      <div style={{ display: "flex", flex: 1, minHeight: 0 }}>
        <LayerPanel visibility={visibility} onChange={setVisibility} />
        <main style={{ flex: 1 }}>
          {runtime.status === "error" && <p role="alert">点云加载失败:{runtime.error?.message}</p>}
          <ThreeCanvas
            chunks={visibility.pointCloud ? runtime.chunks : []}
            trajectory={visibility.trajectory ? runtime.trajectory : []}
          />
        </main>
      </div>
      <StatusBar pointCount={totalPoints} status={runtime.status} />
    </div>
  );
}
```

- [ ] **Step 4: 更新 `App.tsx` 接入路由**

```tsx
import { BrowserRouter, Navigate, Route, Routes } from "react-router-dom";
import { DevLoginPage } from "./session-shell/DevLoginPage.js";
import { SessionShellPage } from "./session-shell/SessionShellPage.js";

export default function App() {
  return (
    <BrowserRouter>
      <Routes>
        <Route path="/login" element={<DevLoginPage />} />
        <Route path="/sessions/:sessionId" element={<SessionShellPage />} />
        <Route path="*" element={<Navigate to="/login" replace />} />
      </Routes>
    </BrowserRouter>
  );
}
```

- [ ] **Step 5: 验证类型检查通过**

Run: `pnpm --filter @hdmap/studio-web run typecheck`
Expected: PASS。

- [ ] **Step 6: Commit**

```bash
git add apps/studio-web/src/session-shell apps/studio-web/src/App.tsx
git commit -m "feat(studio-web): session-shell 宽屏工作台布局与路由"
```

---

### Task 6: Playwright 浏览器冒烟测试 + docker-compose 接入

**Files:**
- Create: `apps/studio-web/playwright.config.ts`
- Create: `apps/studio-web/test/e2e/session-viewer.spec.ts`
- Create: `apps/studio-web/Dockerfile`
- Modify: `infra/compose/docker-compose.yml`

**Interfaces:**
- Consumes: Task 1-5 的完整前端应用
- Produces: `studio-web` 服务名(端口 5173),docker compose 整栈可访问的最终用户入口——M0-5 端到端演示直接打开此地址验证。

- [ ] **Step 1: 创建 `playwright.config.ts`**

```typescript
import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./test/e2e",
  webServer: {
    command: "pnpm run preview",
    port: 5173,
    reuseExistingServer: !process.env.CI,
  },
  use: {
    baseURL: "http://localhost:5173",
  },
});
```

- [ ] **Step 2: 写 `test/e2e/session-viewer.spec.ts`**

真实浏览器冒烟测试:验证登录后能看到会话工作台三大区域和 WebGL 画布。此测试依赖真实后端栈(`docker compose` 已启动,数据已由 M0-5 的夹具脚本灌入),不使用 MSW——MSW 只用于 Task 2-5 的单元/组件测试隔离验证前端自身逻辑,Playwright 冒烟测试验证的是前端与真实后端的集成,与 M0-5 的端到端演示脚本共享同一套夹具数据。

```typescript
import { expect, test } from "@playwright/test";

const FIXTURE_SESSION_ID = process.env.E2E_FIXTURE_SESSION_ID ?? "";

test.skip(!FIXTURE_SESSION_ID, "需要 M0-5 夹具脚本先灌入数据并设置 E2E_FIXTURE_SESSION_ID");

test("engineer can log in and see the session workbench with a rendered canvas", async ({ page }) => {
  await page.goto("/login");
  await page.getByLabel("账号").fill("e2e-engineer");
  await page.getByLabel("会话 ID").fill(FIXTURE_SESSION_ID);
  await page.getByRole("button", { name: "进入会话" }).click();

  await expect(page.getByText(`会话:${FIXTURE_SESSION_ID}`)).toBeVisible();
  await expect(page.getByTestId("three-canvas-container")).toBeVisible();
  await expect(page.locator("canvas")).toHaveCount(1);
});
```

- [ ] **Step 3: 创建 `Dockerfile`**

```dockerfile
FROM node:20-slim AS build
WORKDIR /workspace
COPY pnpm-workspace.yaml package.json ./
COPY packages/contracts packages/contracts
COPY apps/studio-web apps/studio-web
RUN corepack enable && corepack prepare pnpm@9.12.0 --activate
RUN pnpm install --frozen-lockfile=false
RUN pnpm --filter @hdmap/contracts run generate
RUN pnpm --filter @hdmap/studio-web run build

FROM node:20-slim
WORKDIR /app
RUN npm install -g serve@14
COPY --from=build /workspace/apps/studio-web/dist ./dist
EXPOSE 5173
CMD ["serve", "-s", "dist", "-l", "5173"]
```

- [ ] **Step 4: 在 `infra/compose/docker-compose.yml` 追加 `studio-web` 服务块**

```yaml
  studio-web:
    build:
      context: ../..
      dockerfile: apps/studio-web/Dockerfile
    ports:
      - "5173:5173"
    depends_on:
      studio-api:
        condition: service_healthy
```

- [ ] **Step 5: 安装 Playwright 浏览器并验证配置有效(不依赖真实后端时应跳过而非失败)**

Run: `pnpm --filter @hdmap/studio-web exec playwright install --with-deps chromium && pnpm --filter @hdmap/studio-web run test:e2e`
Expected: 测试因 `E2E_FIXTURE_SESSION_ID` 未设置而 SKIP(退出码 0),不是 FAIL——真正的绿色运行留待 M0-5 设置好夹具环境变量后验证。

- [ ] **Step 6: 验证整栈可通过 compose 构建启动**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
```
等待启动后: `curl -sf http://localhost:5173`
Expected: 返回 HTML(状态码 200)。

Run(清理): `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/playwright.config.ts apps/studio-web/test/e2e apps/studio-web/Dockerfile infra/compose/docker-compose.yml
git commit -m "test(studio-web): Playwright 冒烟测试骨架;infra: studio-web 接入 Docker Compose"
```

---

## 完成后交给下一个计划的契约

- Playwright 冒烟测试 `apps/studio-web/test/e2e/session-viewer.spec.ts` 读取环境变量 `E2E_FIXTURE_SESSION_ID`——M0-5 的端到端夹具脚本创建会话后,必须把生成的 `sessionId` 通过该环境变量传给 `pnpm --filter @hdmap/studio-web run test:e2e`,这是让该测试从 SKIP 变为真正执行并 PASS 的唯一方式。
- `DevLoginPage` 期望的角色列表(`MAP_EDITOR`/`MAP_REVIEWER`/`DEPLOYMENT_MANAGER`/`SYSTEM_WORKER`)与后端 `Role` 枚举一致;M0-5 演示脚本如需以 `ROBOT_GATEWAY` 身份操作(资产登记),应直接调用 API 而非通过此登录页(登录页只服务地图工程师/评审/交付/系统管理员四种人机交互角色)。
