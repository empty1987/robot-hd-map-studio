# M1-3 子阶段 A:编辑地基 + WAYPOINT 端到端打通 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在前端把编辑协议地基(编辑锁生命周期、操作批次提交、5 秒节流自动保存、冲突处理)跑通,并用 `WAYPOINT`(唯一的纯 `Point Z` 类型)验证"拾取 → 贴地 → 建对象 → 提交 → 保存 → 刷新后仍在"整条链路,完全复用已合并的 `RevisionModule`/`FeatureModule` 后端端点,不修改后端任何代码。

**Architecture:** 新建三个前端模块(`revision-store`/`editor-tools`/`feature-inspector`),扩展 `api-client`/`point-cloud-runtime`/`scene-renderer`/`session-shell`。`revision-store` 是唯一网络写入口(Zustand store + 模块级 `ApiClient`/定时器闭包状态),内部拆成纯函数状态转换(`revisionReducers.ts`,零依赖、可单测)与副作用编排(`useRevisionStore.ts`,负责发请求、调度节流/心跳定时器)。`editor-tools`/`feature-inspector` 只通过 `enqueueOperation` 写入队列,不直接发 HTTP 请求。点云拾取复用 `@pnext/three-loader` 的 `PointCloudOctree.pick()`,不自己实现射线求交。

**Tech Stack:** 延续 M0-4 前端基线:React 19、TypeScript 严格模式、Vite、Vitest + Testing Library(单元/组件测试)、Playwright(e2e)、Three.js ~0.160、`@pnext/three-loader` 1.0.0、Zustand 5、TanStack Query 5、`@hdmap/contracts`(M1-1/M1-2 已生成 `MapRevision`/`AcquireLockResponse`/`EditOperationInput`/`SubmitOperationsRequest`/`SubmitOperationsResponse`/`SemanticFeature` 类型,本计划不修改契约)。

## Global Constraints

- 编辑锁令牌(`lockToken`)只存在于 `revision-store` 的内存状态(Zustand,非 persist),不写入 localStorage/sessionStorage,不出现在 URL——与 M0-4 已确立的 token 处理原则一致。
- 拾取/贴地判定失败(`confident:false`)时必须阻止创建对象、显示阻塞提示,不得虚构 Z 值(蓝图核心不变量 #6)。
- 前端不做任何"通过/失败"质量判定;`WAYPOINT` 创建阶段的贴地置信度检查是几何前置条件,不是质量校验。
- `pendingOperations` 中每一条的 `operationId` 由前端生成一次并固定不变——重试、`REVISION_CONFLICT` 后的重放都复用同一个 `operationId`,依赖后端已实现的幂等语义。
- `revision-store` 不直接操作 Three.js 场景对象或相机状态;`scene-renderer` 订阅 store 状态后自行同步渲染对象。
- `editor-tools`/`feature-inspector` 不直接发起 HTTP 请求;所有写操作经 `revision-store.enqueueOperation` 统一入队,由 `revision-store` 内部的节流提交器统一发送。
- 后端 `POST .../feature-operations` 是整批原子应用(见 M1-2 计划),`ApiError` 不携带具体哪个 `operationId` 出错;因此 `FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT` 时把**本次提交批次里的全部操作**标记为 blocked(而不是精确定位单个操作)——子阶段 A 里每次批次通常只含用户刚确认的单个操作,这个简化已经满足"定位到触发该操作的表单"的实际效果;如果后续子阶段发现批次经常混装多个不同表单的操作,需要后端先补充按操作定位错误的能力,不是前端能单方面解决的,记录为交给后续子阶段的已知限制。
- 所有 `additionalProperties: true` 的契约字段(`EditOperationInput.payload`/`SemanticFeature.geometry`/`SemanticFeature.properties`)在 TypeScript 里是 `{ [key: string]: unknown }` 形状;从这些字段读出更具体的形状时一律用 `as unknown as X` 两段式断言(直接 `as X` 会被 TS 拒绝,因为索引签名类型与具体字段类型互不兼容),写入时不需要断言(字面量对象天然满足索引签名的 `unknown` 值约束)。
- 全部新文件遵循仓库现有 ESM 规范:相对导入必须带 `.js` 后缀(即使源文件是 `.ts`/`.tsx`)。

---

## 文件结构总览

```text
apps/studio-web/src/
├── api-client/
│   ├── client.ts                       # 新增 post/del 方法(Modify)
│   ├── client.test.ts                  # 新增 post/del 测试(Modify)
│   ├── errors.ts                       # 新增 4 个错误码分支(Modify)
│   ├── errors.test.ts                  # 新增(Create)
│   ├── revisionApi.ts                  # 新增(Create)
│   └── revisionApi.test.ts             # 新增(Create)
├── revision-store/
│   ├── revisionReducers.ts             # 新增:纯函数状态转换(Create)
│   ├── revisionReducers.test.ts        # 新增(Create)
│   ├── scheduler.ts                    # 新增:可重置定时器 + 退避延迟纯函数(Create)
│   ├── scheduler.test.ts               # 新增(Create)
│   ├── useRevisionStore.ts             # 新增:Zustand store,粘合 reducers/scheduler/api(Create)
│   └── useRevisionStore.test.ts        # 新增(Create)
├── point-cloud-runtime/
│   ├── pickGround.ts                   # 新增(Create)
│   └── pickGround.test.ts              # 新增(Create)
├── scene-renderer/
│   ├── pickRay.ts                      # 新增:屏幕坐标 → 世界射线(Create)
│   ├── pickRay.test.ts                 # 新增(Create)
│   ├── WaypointMarker.ts               # 新增:WAYPOINT 占位几何体构造(Create)
│   ├── WaypointMarker.test.ts          # 新增(Create)
│   ├── SceneCanvas.tsx                 # 新增点击桥接、marker 同步(Modify)
│   ├── StatusBar.tsx                   # 新增 waypointCount 展示(Modify)
│   └── StatusBar.test.tsx              # 同步更新(Modify)
├── editor-tools/
│   ├── toolStore.ts                    # 新增:工具模式/选中态(Create)
│   ├── toolStore.test.ts               # 新增(Create)
│   ├── waypointOperations.ts           # 新增:CREATE/UPDATE/DELETE 操作构造纯函数(Create)
│   ├── waypointOperations.test.ts      # 新增(Create)
│   ├── ToolBar.tsx                     # 新增(Create)
│   └── ToolBar.test.tsx                # 新增(Create)
├── feature-inspector/
│   ├── WaypointForm.tsx                # 新增(Create)
│   ├── WaypointForm.test.tsx           # 新增(Create)
│   ├── FeatureInspectorPanel.tsx       # 新增(Create)
│   └── FeatureInspectorPanel.test.tsx  # 新增(Create)
├── session-shell/
│   ├── SessionTopBar.tsx               # 新增锁/保存状态展示(Modify)
│   └── SessionTopBar.test.tsx          # 同步更新(Modify)
└── App.tsx                              # 顶层拼装(Modify)

apps/studio-web/e2e/
├── registerFixture.ts                  # 新增 reviewerToken(Modify)
└── waypoint-editing.spec.ts            # 新增(Create)
```

---

### Task 1: api-client 扩展(post/delete 方法、新错误码、revisionApi 封装)

**Files:**
- Modify: `apps/studio-web/src/api-client/client.ts`
- Modify: `apps/studio-web/src/api-client/client.test.ts`
- Modify: `apps/studio-web/src/api-client/errors.ts`
- Create: `apps/studio-web/src/api-client/errors.test.ts`
- Create: `apps/studio-web/src/api-client/revisionApi.ts`
- Create: `apps/studio-web/src/api-client/revisionApi.test.ts`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `AcquireLockResponse`/`MapRevision`/`SemanticFeature`/`SubmitOperationsRequest`/`SubmitOperationsResponse`(已由 M1-1/M1-2 生成)。
- Produces: `ApiClient.post<T>(path, body, headers?)`、`ApiClient.del(path, headers?)`;`revisionApi.ts` 的 `acquireOrRenewLock(client, sessionId)`/`releaseLock(client, revisionId, lockToken)`/`submitFeatureOperations(client, revisionId, lockToken, request)`/`getRevision(client, revisionId)`/`listFeatures(client, revisionId)`——Task 3 的 `useRevisionStore.ts` 直接调用这五个函数,不重新拼接 URL。

- [ ] **Step 1: 写失败测试(RED)—— `client.test.ts` 追加 post/del 用例**

在文件末尾 `describe("ApiClient", ...)` 块内追加(紧跟已有的最后一个 `it`,闭合括号前):

```typescript
  it("post sends JSON body with extra headers and returns parsed JSON", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ ok: true }), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    const result = await client.post<{ ok: boolean }>(
      "/map-revisions/rev-1/feature-operations",
      { expectedVersion: 0, operations: [] },
      { "X-Lock-Token": "lock-1" },
    );

    expect(result).toEqual({ ok: true });
    expect(fetchMock).toHaveBeenCalledWith(
      "http://api.test/map-revisions/rev-1/feature-operations",
      {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-123",
          "Content-Type": "application/json",
          "X-Lock-Token": "lock-1",
        },
        body: JSON.stringify({ expectedVersion: 0, operations: [] }),
      },
    );
  });

  it("post throws ApiClientError on non-2xx JSON error", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "LOCK_CONFLICT", message: "锁冲突", traceId: "t1" }), {
        status: 409,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.post("/map-sessions/s1/revision/lock", {})).rejects.toMatchObject({
      code: "LOCK_CONFLICT",
      status: 409,
    });
  });

  it("del sends DELETE with extra headers and resolves on 204", async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    await client.del("/map-revisions/rev-1/lock", { "X-Lock-Token": "lock-1" });

    expect(fetchMock).toHaveBeenCalledWith("http://api.test/map-revisions/rev-1/lock", {
      method: "DELETE",
      headers: { Authorization: "Bearer tok-123", "X-Lock-Token": "lock-1" },
    });
  });

  it("del throws ApiClientError on non-2xx response", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "REVISION_NOT_FOUND", message: "草稿不存在", traceId: null }), {
        status: 404,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.del("/map-revisions/missing/lock")).rejects.toMatchObject({
      code: "REVISION_NOT_FOUND",
      status: 404,
    });
  });
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/api-client/client.test.ts`
Expected: FAIL(`client.post`/`client.del` 不存在)。

- [ ] **Step 3: 重构 `client.ts`,新增 `post`/`del`,提取共享的 `request`/`parseJson` 私有辅助**

用以下内容整体替换 `client.ts`:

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
    const response = await this.request(path, {});
    if (!response.ok) {
      throw await toApiClientError(response);
    }
    return parseJson<T>(response);
  }

  async post<T>(
    path: string,
    body: unknown,
    headers: Record<string, string> = {},
  ): Promise<T> {
    const response = await this.request(path, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...headers },
      body: JSON.stringify(body),
    });
    if (!response.ok) {
      throw await toApiClientError(response);
    }
    return parseJson<T>(response);
  }

  async del(path: string, headers: Record<string, string> = {}): Promise<void> {
    const response = await this.request(path, { method: "DELETE", headers });
    if (!response.ok) {
      throw await toApiClientError(response);
    }
  }

  private async request(path: string, init: RequestInit): Promise<Response> {
    try {
      return await fetch(`${this.baseUrl}${path}`, {
        ...init,
        headers: { Authorization: `Bearer ${this.token}`, ...init.headers },
      });
    } catch {
      throw new ApiClientError({
        code: "NETWORK_ERROR",
        message: "网络连接失败",
        status: null,
        traceId: null,
      });
    }
  }
}

async function parseJson<T>(response: Response): Promise<T> {
  try {
    return (await response.json()) as T;
  } catch {
    throw new ApiClientError({
      code: "NETWORK_ERROR",
      message: `响应解析失败(HTTP ${response.status})`,
      status: response.status,
      traceId: null,
    });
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

- [ ] **Step 4: 运行测试验证通过(含既有 get 测试无回归)**

Run: `pnpm --filter studio-web exec vitest run src/api-client/client.test.ts`
Expected: PASS(9 tests:原有 5 个 + 新增 4 个)。

- [ ] **Step 5: 写失败测试(RED)—— `errors.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { ApiClientError, describeApiError } from "./errors.js";

function errorWithCode(code: Parameters<typeof describeApiError>[0]["code"]): ApiClientError {
  return new ApiClientError({ code, message: "x", status: 409, traceId: null });
}

describe("describeApiError", () => {
  it("maps LOCK_CONFLICT to a read-only-degrade message", () => {
    expect(describeApiError(errorWithCode("LOCK_CONFLICT"))).toContain("只读");
  });

  it("maps REVISION_CONFLICT to a version-sync message", () => {
    expect(describeApiError(errorWithCode("REVISION_CONFLICT"))).toContain("最新版本");
  });

  it("maps FEATURE_VALIDATION_ERROR to a validation message", () => {
    expect(describeApiError(errorWithCode("FEATURE_VALIDATION_ERROR"))).toContain("不合法");
  });

  it("maps FEATURE_CONFLICT to an id-conflict message", () => {
    expect(describeApiError(errorWithCode("FEATURE_CONFLICT"))).toContain("ID 冲突");
  });

  it("still maps pre-existing codes (no regression)", () => {
    expect(describeApiError(errorWithCode("UNAUTHORIZED"))).toContain("登录状态无效");
  });
});
```

- [ ] **Step 6: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/api-client/errors.test.ts`
Expected: FAIL(四个新分支落入 `default`,断言不匹配)。

- [ ] **Step 7: 在 `errors.ts` 的 `switch` 里、`case "VALIDATION_ERROR":` 之前插入四个新分支**

找到:
```typescript
    case "MANIFEST_NOT_READY":
      return "点云正在处理中";
    case "VALIDATION_ERROR":
```

改为:
```typescript
    case "MANIFEST_NOT_READY":
      return "点云正在处理中";
    case "LOCK_CONFLICT":
      return "编辑锁被占用,已切换为只读模式";
    case "REVISION_CONFLICT":
      return "草稿已被更新,正在同步最新版本";
    case "FEATURE_VALIDATION_ERROR":
      return "对象属性或几何不合法,请检查后重新提交";
    case "FEATURE_CONFLICT":
      return "对象 ID 冲突,请刷新页面后重试";
    case "VALIDATION_ERROR":
```

- [ ] **Step 8: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/api-client/errors.test.ts`
Expected: PASS(5 tests)。

- [ ] **Step 9: 写失败测试(RED)—— `revisionApi.test.ts`**

```typescript
import { describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import {
  acquireOrRenewLock,
  getRevision,
  listFeatures,
  releaseLock,
  submitFeatureOperations,
} from "./revisionApi.js";

function fakeClient() {
  return {
    get: vi.fn(),
    post: vi.fn(),
    del: vi.fn(),
  } as unknown as ApiClient;
}

describe("revisionApi", () => {
  it("acquireOrRenewLock posts to the session lock endpoint with an empty body", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ revisionId: "r1" });

    const result = await acquireOrRenewLock(client, "session-1");

    expect(client.post).toHaveBeenCalledWith("/map-sessions/session-1/revision/lock", {});
    expect(result).toEqual({ revisionId: "r1" });
  });

  it("releaseLock deletes with the lock token header", async () => {
    const client = fakeClient();

    await releaseLock(client, "rev-1", "lock-1");

    expect(client.del).toHaveBeenCalledWith("/map-revisions/rev-1/lock", {
      "X-Lock-Token": "lock-1",
    });
  });

  it("submitFeatureOperations posts the request body with the lock token header", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ version: 1, appliedCount: 1 });
    const request = { expectedVersion: 0, operations: [] };

    const result = await submitFeatureOperations(client, "rev-1", "lock-1", request);

    expect(client.post).toHaveBeenCalledWith(
      "/map-revisions/rev-1/feature-operations",
      request,
      { "X-Lock-Token": "lock-1" },
    );
    expect(result).toEqual({ version: 1, appliedCount: 1 });
  });

  it("getRevision gets the revision detail endpoint", async () => {
    const client = fakeClient();

    await getRevision(client, "rev-1");

    expect(client.get).toHaveBeenCalledWith("/map-revisions/rev-1");
  });

  it("listFeatures gets the features list endpoint", async () => {
    const client = fakeClient();

    await listFeatures(client, "rev-1");

    expect(client.get).toHaveBeenCalledWith("/map-revisions/rev-1/features");
  });
});
```

- [ ] **Step 10: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/api-client/revisionApi.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 11: 创建 `revisionApi.ts`**

```typescript
import type {
  AcquireLockResponse,
  MapRevision,
  SemanticFeature,
  SubmitOperationsRequest,
  SubmitOperationsResponse,
} from "@hdmap/contracts";
import type { ApiClient } from "./client.js";

/**
 * RevisionModule/FeatureModule 端点的类型化封装(M1-1/M1-2 已定义、未修改的端点),
 * 供 revision-store 调用——store 不自己拼 URL 字符串,避免各处散落。
 */

export function acquireOrRenewLock(
  client: ApiClient,
  sessionId: string,
): Promise<AcquireLockResponse> {
  return client.post<AcquireLockResponse>(`/map-sessions/${sessionId}/revision/lock`, {});
}

export function releaseLock(
  client: ApiClient,
  revisionId: string,
  lockToken: string,
): Promise<void> {
  return client.del(`/map-revisions/${revisionId}/lock`, { "X-Lock-Token": lockToken });
}

export function submitFeatureOperations(
  client: ApiClient,
  revisionId: string,
  lockToken: string,
  request: SubmitOperationsRequest,
): Promise<SubmitOperationsResponse> {
  return client.post<SubmitOperationsResponse>(
    `/map-revisions/${revisionId}/feature-operations`,
    request,
    { "X-Lock-Token": lockToken },
  );
}

export function getRevision(client: ApiClient, revisionId: string): Promise<MapRevision> {
  return client.get<MapRevision>(`/map-revisions/${revisionId}`);
}

export function listFeatures(
  client: ApiClient,
  revisionId: string,
): Promise<SemanticFeature[]> {
  return client.get<SemanticFeature[]>(`/map-revisions/${revisionId}/features`);
}
```

- [ ] **Step 12: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/api-client/revisionApi.test.ts`
Expected: PASS(5 tests)。

- [ ] **Step 13: 全量前端测试 + typecheck 回归检查**

Run: `pnpm --filter studio-web run test && pnpm --filter studio-web run typecheck`
Expected: 全部通过,无回归。

- [ ] **Step 14: Commit**

```bash
git add apps/studio-web/src/api-client/
git commit -m "feat(studio-web): api-client 扩展 post/delete 与 RevisionModule/FeatureModule 端点封装"
```

---

### Task 2: revision-store 纯函数 —— 状态转换 reducers 与调度器

**Files:**
- Create: `apps/studio-web/src/revision-store/revisionReducers.ts`
- Create: `apps/studio-web/src/revision-store/revisionReducers.test.ts`
- Create: `apps/studio-web/src/revision-store/scheduler.ts`
- Create: `apps/studio-web/src/revision-store/scheduler.test.ts`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `AcquireLockResponse`/`EditOperationInput`/`MapRevision`/`SemanticFeature`/`SubmitOperationsResponse`。
- Produces: `RevisionState`(含 `lockState`/`lockMessage`/`revisionId`/`version`/`lockToken`/`expiresAt`/`pendingOperations`/`features`/`saveStatus`/`saveMessage`)、`initialRevisionState`、reducer 函数 `withAcquiring`/`withLockAcquired`/`withLockUnavailable`/`withLockLost`/`withFeaturesLoaded`/`withOperationEnqueued`/`withSaveStarted`/`withSaveSucceeded`/`withSaveNetworkError`/`withRevisionRefreshed`/`withBatchBlocked`、选择器 `selectSubmittableOperations`/`selectEffectiveFeatures`——Task 3 的 `useRevisionStore.ts` 与 Task 7 的 `SceneCanvas.tsx`(通过 `selectEffectiveFeatures`)直接使用这些导出,不重新实现状态转换逻辑。`Scheduler`/`createScheduler`/`SAVE_THROTTLE_MS`/`LOCK_HEARTBEAT_INTERVAL_MS`/`networkRetryDelay`——Task 3 直接使用。

- [ ] **Step 1: 写失败测试(RED)—— `revisionReducers.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SemanticFeature,
  SubmitOperationsResponse,
} from "@hdmap/contracts";
import {
  initialRevisionState,
  selectEffectiveFeatures,
  selectSubmittableOperations,
  withAcquiring,
  withBatchBlocked,
  withFeaturesLoaded,
  withLockAcquired,
  withLockLost,
  withLockUnavailable,
  withOperationEnqueued,
  withRevisionRefreshed,
  withSaveNetworkError,
  withSaveStarted,
  withSaveSucceeded,
} from "./revisionReducers.js";

const lockResponse: AcquireLockResponse = {
  revisionId: "rev-1",
  lockToken: "lock-1",
  expiresAt: "2026-08-15T00:00:45Z",
  version: 0,
};

function createOp(operationId: string, featureId: string): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 },
    },
  };
}

describe("revisionReducers", () => {
  it("withAcquiring sets lockState to acquiring and clears any prior message", () => {
    const state = withAcquiring({ ...initialRevisionState, lockMessage: "旧消息" });
    expect(state.lockState).toBe("acquiring");
    expect(state.lockMessage).toBeNull();
  });

  it("withLockAcquired stores revisionId/version/lockToken/expiresAt and sets lockState=held", () => {
    const state = withLockAcquired(initialRevisionState, lockResponse);
    expect(state.lockState).toBe("held");
    expect(state.revisionId).toBe("rev-1");
    expect(state.version).toBe(0);
    expect(state.lockToken).toBe("lock-1");
    expect(state.expiresAt).toBe("2026-08-15T00:00:45Z");
  });

  it("withLockUnavailable degrades to conflict state without a token", () => {
    const held = withLockAcquired(initialRevisionState, lockResponse);
    const state = withLockUnavailable(held, "编辑锁被占用");
    expect(state.lockState).toBe("conflict");
    expect(state.lockMessage).toBe("编辑锁被占用");
    expect(state.lockToken).toBeNull();
  });

  it("withLockLost clears the token and sets lockState=lost", () => {
    const held = withLockAcquired(initialRevisionState, lockResponse);
    const state = withLockLost(held, "编辑锁已丢失");
    expect(state.lockState).toBe("lost");
    expect(state.lockToken).toBeNull();
  });

  it("withFeaturesLoaded replaces the server-confirmed feature list", () => {
    const feature = { id: "f1" } as SemanticFeature;
    const state = withFeaturesLoaded(initialRevisionState, [feature]);
    expect(state.features).toEqual([feature]);
  });

  it("withOperationEnqueued appends an unblocked pending operation", () => {
    const op = createOp("op-1", "f1");
    const state = withOperationEnqueued(initialRevisionState, op);
    expect(state.pendingOperations).toEqual([{ operation: op, blocked: false, errorMessage: null }]);
  });

  it("selectSubmittableOperations excludes blocked operations", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const state = withBatchBlocked(
      withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2),
      ["op-1"],
      "校验失败",
    );
    expect(selectSubmittableOperations(state)).toEqual([op2]);
  });

  it("withSaveSucceeded removes submitted operations and advances version", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.pendingOperations).toEqual([]);
    expect(state.version).toBe(1);
    expect(state.saveStatus).toBe("saved");
  });

  it("withSaveSucceeded keeps operations outside the submitted batch", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const enqueued = withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2);
    const response: SubmitOperationsResponse = { version: 1, appliedCount: 1 };

    const state = withSaveSucceeded(enqueued, response, ["op-1"]);

    expect(state.pendingOperations.map((p) => p.operation.operationId)).toEqual(["op-2"]);
  });

  it("withSaveNetworkError sets saveStatus=retrying and keeps pendingOperations untouched", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);

    const state = withSaveNetworkError(enqueued, "网络中断");

    expect(state.saveStatus).toBe("retrying");
    expect(state.pendingOperations).toHaveLength(1);
  });

  it("withRevisionRefreshed updates version/features but keeps pendingOperations' operationId unchanged (rebase)", () => {
    const op = createOp("op-1", "f1");
    const enqueued = withOperationEnqueued(initialRevisionState, op);
    const revision = { id: "rev-1", sessionId: "s1", version: 3 } as MapRevision;
    const features = [{ id: "f0" } as SemanticFeature];

    const state = withRevisionRefreshed(enqueued, revision, features);

    expect(state.version).toBe(3);
    expect(state.features).toEqual(features);
    expect(state.pendingOperations.map((p) => p.operation.operationId)).toEqual(["op-1"]);
    expect(state.saveStatus).toBe("retrying");
  });

  it("withBatchBlocked marks only the submitted operations and stops auto-retry for them", () => {
    const op1 = createOp("op-1", "f1");
    const op2 = createOp("op-2", "f2");
    const enqueued = withOperationEnqueued(withOperationEnqueued(initialRevisionState, op1), op2);

    const state = withBatchBlocked(enqueued, ["op-1"], "缺少必填属性");

    const blocked = state.pendingOperations.find((p) => p.operation.operationId === "op-1");
    const unblocked = state.pendingOperations.find((p) => p.operation.operationId === "op-2");
    expect(blocked?.blocked).toBe(true);
    expect(blocked?.errorMessage).toBe("缺少必填属性");
    expect(unblocked?.blocked).toBe(false);
    expect(state.saveStatus).toBe("error");
  });

  it("withSaveStarted sets saveStatus=saving and clears the previous message", () => {
    const state = withSaveStarted({ ...initialRevisionState, saveMessage: "旧消息" });
    expect(state.saveStatus).toBe("saving");
    expect(state.saveMessage).toBeNull();
  });

  describe("selectEffectiveFeatures", () => {
    it("merges a pending CREATE_FEATURE on top of the server feature list", () => {
      const op = createOp("op-1", "f1");
      const state = withOperationEnqueued({ ...initialRevisionState, revisionId: "rev-1" }, op);

      const effective = selectEffectiveFeatures(state);

      expect(effective).toHaveLength(1);
      expect(effective[0]?.id).toBe("f1");
      expect(effective[0]?.featureType).toBe("WAYPOINT");
    });

    it("a pending DELETE_FEATURE hides a server-confirmed feature", () => {
      const serverFeature = {
        id: "f1",
        revisionId: "rev-1",
        featureType: "WAYPOINT",
        geometry: {},
        properties: {},
        createdAt: "x",
        updatedAt: "x",
      } as SemanticFeature;
      const loaded = withFeaturesLoaded(initialRevisionState, [serverFeature]);
      const deleteOp: EditOperationInput = {
        operationId: "op-del",
        type: "DELETE_FEATURE",
        payload: { featureId: "f1" },
      };
      const state = withOperationEnqueued(loaded, deleteOp);

      expect(selectEffectiveFeatures(state)).toEqual([]);
    });
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/revisionReducers.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `revisionReducers.ts`**

```typescript
import type {
  AcquireLockResponse,
  EditOperationInput,
  MapRevision,
  SemanticFeature,
  SubmitOperationsResponse,
} from "@hdmap/contracts";

export type LockState = "idle" | "acquiring" | "held" | "conflict" | "lost";
export type SaveStatus = "idle" | "saving" | "saved" | "retrying" | "error";

export interface PendingOperation {
  operation: EditOperationInput;
  /** FEATURE_VALIDATION_ERROR / FEATURE_CONFLICT 命中后置 true,退出自动提交队列
   *  (仍保留在数组里,供 feature-inspector 定位错误信息)。 */
  blocked: boolean;
  errorMessage: string | null;
}

export interface RevisionState {
  lockState: LockState;
  lockMessage: string | null;
  revisionId: string | null;
  version: number | null;
  lockToken: string | null;
  expiresAt: string | null;
  pendingOperations: PendingOperation[];
  /** 服务端已确认的对象列表(GET .../features 的结果);不含尚未提交成功的本地草稿对象。 */
  features: SemanticFeature[];
  saveStatus: SaveStatus;
  saveMessage: string | null;
}

export const initialRevisionState: RevisionState = {
  lockState: "idle",
  lockMessage: null,
  revisionId: null,
  version: null,
  lockToken: null,
  expiresAt: null,
  pendingOperations: [],
  features: [],
  saveStatus: "idle",
  saveMessage: null,
};

export function withAcquiring(state: RevisionState): RevisionState {
  return { ...state, lockState: "acquiring", lockMessage: null };
}

export function withLockAcquired(
  state: RevisionState,
  response: AcquireLockResponse,
): RevisionState {
  return {
    ...state,
    lockState: "held",
    lockMessage: null,
    revisionId: response.revisionId,
    version: response.version,
    lockToken: response.lockToken,
    expiresAt: response.expiresAt,
  };
}

/** 锁被他人占用(LOCK_CONFLICT)或当前角色无编辑权限(FORBIDDEN),效果一致:降级只读。 */
export function withLockUnavailable(state: RevisionState, message: string): RevisionState {
  return { ...state, lockState: "conflict", lockMessage: message, lockToken: null };
}

/** 已持有锁后被抢占(心跳续期或提交时收到 LOCK_CONFLICT 且重新取锁失败)。 */
export function withLockLost(state: RevisionState, message: string): RevisionState {
  return { ...state, lockState: "lost", lockMessage: message, lockToken: null };
}

export function withFeaturesLoaded(
  state: RevisionState,
  features: SemanticFeature[],
): RevisionState {
  return { ...state, features };
}

export function withOperationEnqueued(
  state: RevisionState,
  operation: EditOperationInput,
): RevisionState {
  return {
    ...state,
    pendingOperations: [
      ...state.pendingOperations,
      { operation, blocked: false, errorMessage: null },
    ],
  };
}

export function withSaveStarted(state: RevisionState): RevisionState {
  return { ...state, saveStatus: "saving", saveMessage: null };
}

/** 提交成功:被本批提交的操作从队列移出,version 前进。 */
export function withSaveSucceeded(
  state: RevisionState,
  response: SubmitOperationsResponse,
  submittedOperationIds: readonly string[],
): RevisionState {
  const submitted = new Set(submittedOperationIds);
  return {
    ...state,
    version: response.version,
    pendingOperations: state.pendingOperations.filter(
      (p) => !submitted.has(p.operation.operationId),
    ),
    saveStatus: "saved",
    saveMessage: null,
  };
}

export function withSaveNetworkError(state: RevisionState, message: string): RevisionState {
  return { ...state, saveStatus: "retrying", saveMessage: message };
}

/**
 * REVISION_CONFLICT:刷新本地 version 与服务端对象列表;pendingOperations 原样保留
 * (operationId 不变)以便下一轮节流重放——这就是规格里说的"rebase"的全部含义,
 * 不需要对操作本身做任何坐标/属性变换。
 */
export function withRevisionRefreshed(
  state: RevisionState,
  revision: MapRevision,
  features: SemanticFeature[],
): RevisionState {
  return {
    ...state,
    version: revision.version,
    features,
    saveStatus: "retrying",
    saveMessage: "草稿版本已更新,正在重新提交",
  };
}

/**
 * FEATURE_VALIDATION_ERROR / FEATURE_CONFLICT:批次提交是整批原子的,后端不会告诉
 * 前端具体哪个 operationId 出错,所以把"本次提交的整批"标记为 blocked——见本文件
 * Global Constraints 里对这个简化的说明。
 */
export function withBatchBlocked(
  state: RevisionState,
  submittedOperationIds: readonly string[],
  errorMessage: string,
): RevisionState {
  const blockedIds = new Set(submittedOperationIds);
  return {
    ...state,
    pendingOperations: state.pendingOperations.map((p) =>
      blockedIds.has(p.operation.operationId) ? { ...p, blocked: true, errorMessage } : p,
    ),
    saveStatus: "error",
    saveMessage: errorMessage,
  };
}

/** 只有未 blocked 的操作参与下一轮自动提交。 */
export function selectSubmittableOperations(state: RevisionState): EditOperationInput[] {
  return state.pendingOperations.filter((p) => !p.blocked).map((p) => p.operation);
}

interface WaypointCreateOrUpdatePayload {
  featureId: string;
  featureType?: string;
  geometry: SemanticFeature["geometry"];
  properties: SemanticFeature["properties"];
}

interface DeleteFeaturePayload {
  featureId: string;
}

/**
 * 把"服务端已确认对象" + "本地未提交的 pendingOperations"合并成场景渲染应该展示的
 * 有效对象列表:CREATE_FEATURE/UPDATE_FEATURE 覆盖同 id 的服务端对象(乐观渲染),
 * DELETE_FEATURE 隐藏对应对象。子阶段 A 只有 WAYPOINT 一种类型,足够处理全部三种
 * 操作类型;子阶段 B 新增对象类型时这个合并逻辑不需要改变。
 */
export function selectEffectiveFeatures(state: RevisionState): SemanticFeature[] {
  const byId = new Map(state.features.map((f) => [f.id, f]));

  for (const { operation } of state.pendingOperations) {
    if (operation.type === "CREATE_FEATURE" || operation.type === "UPDATE_FEATURE") {
      const payload = operation.payload as unknown as WaypointCreateOrUpdatePayload;
      const existing = byId.get(payload.featureId);
      byId.set(payload.featureId, {
        id: payload.featureId,
        revisionId: state.revisionId ?? "",
        featureType: payload.featureType ?? existing?.featureType ?? "WAYPOINT",
        geometry: payload.geometry,
        properties: payload.properties,
        createdAt: existing?.createdAt ?? new Date(0).toISOString(),
        updatedAt: existing?.updatedAt ?? new Date(0).toISOString(),
      });
    } else if (operation.type === "DELETE_FEATURE") {
      const payload = operation.payload as unknown as DeleteFeaturePayload;
      byId.delete(payload.featureId);
    }
  }

  return [...byId.values()];
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/revisionReducers.test.ts`
Expected: PASS(15 tests)。

- [ ] **Step 5: 写失败测试(RED)—— `scheduler.test.ts`**

```typescript
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createScheduler, networkRetryDelay } from "./scheduler.js";

describe("createScheduler", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("calls the callback after the delay", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(999);
    expect(fn).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it("re-scheduling before the delay elapses resets the timer (debounce semantics)", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(500);
    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(999);
    expect(fn).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it("cancel prevents a pending callback from firing", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    scheduler.cancel();
    vi.advanceTimersByTime(2000);
    expect(fn).not.toHaveBeenCalled();
  });
});

describe("networkRetryDelay", () => {
  it("doubles the delay per attempt, capped at 30s", () => {
    expect(networkRetryDelay(0)).toBe(1000);
    expect(networkRetryDelay(1)).toBe(2000);
    expect(networkRetryDelay(2)).toBe(4000);
    expect(networkRetryDelay(10)).toBe(30_000);
  });
});
```

- [ ] **Step 6: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/scheduler.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 7: 创建 `scheduler.ts`**

```typescript
export interface Scheduler {
  schedule(fn: () => void, delayMs: number): void;
  cancel(): void;
}

/**
 * 基于 setTimeout 的可重置定时器:再次 schedule() 会取消前一次未触发的调用
 * (debounce 语义),用于"5 秒自动保存节流(队列有新增操作时重新计时)"与
 * "失败后的退避重试调度"。编辑锁心跳续期用同一个原语实现"重复"效果:
 * 每次续期成功/失败后由调用方自己再 schedule 一次,不用 setInterval——这样
 * 冲突/丢锁时可以立即停止,不必等待下一个 interval tick。
 */
export function createScheduler(): Scheduler {
  let handle: ReturnType<typeof setTimeout> | null = null;
  return {
    schedule(fn, delayMs) {
      if (handle !== null) {
        clearTimeout(handle);
      }
      handle = setTimeout(fn, delayMs);
    },
    cancel() {
      if (handle !== null) {
        clearTimeout(handle);
        handle = null;
      }
    },
  };
}

export const SAVE_THROTTLE_MS = 5000;
export const LOCK_HEARTBEAT_INTERVAL_MS = 15_000;

const MAX_NETWORK_RETRY_DELAY_MS = 30_000;

/** 网络错误重试延迟:1s → 2s → 4s → ... 最多 30s,与 chunkLoader/useManifest 已有的退避风格一致。 */
export function networkRetryDelay(attemptIndex: number): number {
  return Math.min(1000 * 2 ** attemptIndex, MAX_NETWORK_RETRY_DELAY_MS);
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/scheduler.test.ts`
Expected: PASS(5 tests)。

- [ ] **Step 9: Commit**

```bash
git add apps/studio-web/src/revision-store/revisionReducers.ts \
  apps/studio-web/src/revision-store/revisionReducers.test.ts \
  apps/studio-web/src/revision-store/scheduler.ts \
  apps/studio-web/src/revision-store/scheduler.test.ts
git commit -m "feat(studio-web): revision-store 纯函数状态转换与调度器"
```

---

### Task 3: revision-store Zustand 封装 —— 锁生命周期与自动保存循环

**Files:**
- Create: `apps/studio-web/src/revision-store/useRevisionStore.ts`
- Create: `apps/studio-web/src/revision-store/useRevisionStore.test.ts`

**Interfaces:**
- Consumes: Task 1 的 `revisionApi.ts`(`acquireOrRenewLock`/`releaseLock`/`submitFeatureOperations`/`getRevision`/`listFeatures`)、`api-client/client.ts` 的 `ApiClient`、`api-client/errors.ts` 的 `ApiClientError`/`describeApiError`;Task 2 的全部 reducer/选择器/调度器。
- Produces: `useRevisionStore`(Zustand hook,状态形状 = `RevisionState & { initialize, teardown, enqueueOperation }`)、重导出的 `selectEffectiveFeatures`——Task 5/6/7/8 直接 `useRevisionStore(selectEffectiveFeatures)` 或 `useRevisionStore((s) => s.enqueueOperation)` 使用,不绕过这个 store 直接调用 `revisionApi`。

- [ ] **Step 1: 写失败测试(RED)—— `useRevisionStore.test.ts`**

```typescript
import { act, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AcquireLockResponse, SemanticFeature } from "@hdmap/contracts";
import { ApiClientError } from "../api-client/errors.js";

const acquireOrRenewLock = vi.fn();
const releaseLock = vi.fn();
const submitFeatureOperations = vi.fn();
const getRevision = vi.fn();
const listFeatures = vi.fn();

// vi.mock 调用会被 Vitest 提升到文件顶部(所有 import 之前执行),所以下面的
// 静态 import "./useRevisionStore.js" 拿到的已经是 mock 过 revisionApi 依赖之后的模块。
vi.mock("../api-client/revisionApi.js", () => ({
  acquireOrRenewLock: (...args: unknown[]) => acquireOrRenewLock(...args),
  releaseLock: (...args: unknown[]) => releaseLock(...args),
  submitFeatureOperations: (...args: unknown[]) => submitFeatureOperations(...args),
  getRevision: (...args: unknown[]) => getRevision(...args),
  listFeatures: (...args: unknown[]) => listFeatures(...args),
}));

import { useRevisionStore } from "./useRevisionStore.js";

const lockResponse: AcquireLockResponse = {
  revisionId: "rev-1",
  lockToken: "lock-1",
  expiresAt: "2026-08-15T00:00:45Z",
  version: 0,
};

function createOp(id: string) {
  return {
    operationId: id,
    type: "CREATE_FEATURE" as const,
    payload: {
      featureId: `f-${id}`,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 },
    },
  };
}

describe("useRevisionStore", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    acquireOrRenewLock.mockReset();
    releaseLock.mockReset();
    submitFeatureOperations.mockReset();
    getRevision.mockReset();
    listFeatures.mockReset();
    listFeatures.mockResolvedValue([]);
    useRevisionStore.getState().teardown();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("initialize acquires the lock and loads existing features on success", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    const feature = { id: "f0" } as SemanticFeature;
    listFeatures.mockResolvedValue([feature]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    expect(useRevisionStore.getState().lockState).toBe("held");
    expect(useRevisionStore.getState().revisionId).toBe("rev-1");
    expect(useRevisionStore.getState().features).toEqual([feature]);
  });

  it("initialize degrades to conflict lockState when the lock is unavailable", async () => {
    acquireOrRenewLock.mockRejectedValue(
      new ApiClientError({ code: "LOCK_CONFLICT", message: "占用", status: 409, traceId: null }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    expect(useRevisionStore.getState().lockState).toBe("conflict");
    expect(listFeatures).not.toHaveBeenCalled();
  });

  it("enqueueOperation schedules a flush that submits after the throttle delay", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockResolvedValue({ version: 1, appliedCount: 1 });
    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });
    expect(submitFeatureOperations).not.toHaveBeenCalled();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(submitFeatureOperations).toHaveBeenCalledWith(
      expect.anything(),
      "rev-1",
      "lock-1",
      { expectedVersion: 0, operations: [createOp("op-1")] },
    );
    await waitFor(() => expect(useRevisionStore.getState().pendingOperations).toEqual([]));
    expect(useRevisionStore.getState().version).toBe(1);
  });

  it("on REVISION_CONFLICT, refreshes version/features and keeps the same operationId for retry", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockRejectedValueOnce(
      new ApiClientError({ code: "REVISION_CONFLICT", message: "冲突", status: 409, traceId: null }),
    );
    getRevision.mockResolvedValue({ id: "rev-1", sessionId: "session-1", version: 5 });
    listFeatures.mockResolvedValue([]);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(useRevisionStore.getState().version).toBe(5);
    expect(useRevisionStore.getState().pendingOperations.map((p) => p.operation.operationId)).toEqual([
      "op-1",
    ]);
  });

  it("on FEATURE_VALIDATION_ERROR, blocks the submitted batch and stops auto-retry", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    submitFeatureOperations.mockRejectedValue(
      new ApiClientError({
        code: "FEATURE_VALIDATION_ERROR",
        message: "缺少必填属性",
        status: 400,
        traceId: null,
      }),
    );

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });
    act(() => {
      useRevisionStore.getState().enqueueOperation(createOp("op-1"));
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);
    expect(useRevisionStore.getState().pendingOperations[0]?.blocked).toBe(true);

    // 再往前推进,不应该有新的提交(blocked 操作不参与自动重试)。
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(submitFeatureOperations).toHaveBeenCalledTimes(1);
  });

  it("teardown releases the lock and cancels pending timers", async () => {
    acquireOrRenewLock.mockResolvedValue(lockResponse);
    releaseLock.mockResolvedValue(undefined);

    await act(async () => {
      await useRevisionStore.getState().initialize("session-1", "token-1");
    });

    act(() => {
      useRevisionStore.getState().teardown();
    });

    expect(releaseLock).toHaveBeenCalledWith(expect.anything(), "rev-1", "lock-1");
    expect(useRevisionStore.getState().lockState).toBe("idle");
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `useRevisionStore.ts`**

```typescript
import { create } from "zustand";
import type { EditOperationInput } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { ApiClientError, describeApiError } from "../api-client/errors.js";
import {
  acquireOrRenewLock,
  getRevision,
  listFeatures,
  releaseLock,
  submitFeatureOperations,
} from "../api-client/revisionApi.js";
import {
  initialRevisionState,
  selectSubmittableOperations,
  withAcquiring,
  withBatchBlocked,
  withFeaturesLoaded,
  withLockAcquired,
  withLockLost,
  withLockUnavailable,
  withOperationEnqueued,
  withRevisionRefreshed,
  withSaveNetworkError,
  withSaveStarted,
  withSaveSucceeded,
  type RevisionState,
} from "./revisionReducers.js";
import {
  createScheduler,
  LOCK_HEARTBEAT_INTERVAL_MS,
  networkRetryDelay,
  SAVE_THROTTLE_MS,
} from "./scheduler.js";

export { selectEffectiveFeatures } from "./revisionReducers.js";
export type { LockState, PendingOperation, RevisionState, SaveStatus } from "./revisionReducers.js";

interface RevisionStoreActions {
  /** 会话页加载完成后调用一次:取锁 → 成功则加载已有对象列表 → 启动心跳续期。 */
  initialize: (sessionId: string, token: string) => Promise<void>;
  /** 离开会话 / 组件卸载:尽力而为释放锁,取消全部定时器,重置状态。 */
  teardown: () => void;
  enqueueOperation: (operation: EditOperationInput) => void;
}

export type RevisionStore = RevisionState & RevisionStoreActions;

// 模块级(非 React state)闭包:ApiClient 实例与当前 sessionId 只在 initialize/teardown
// 之间存在,定时器句柄同理——它们不是需要触发重渲染的数据,不属于 Zustand state。
const saveScheduler = createScheduler();
const heartbeatScheduler = createScheduler();
let client: ApiClient | null = null;
let currentSessionId: string | null = null;
let networkErrorAttempt = 0;

export const useRevisionStore = create<RevisionStore>((set, get) => {
  function scheduleHeartbeat() {
    heartbeatScheduler.schedule(() => {
      void renewLock();
    }, LOCK_HEARTBEAT_INTERVAL_MS);
  }

  async function renewLock() {
    if (!client || !currentSessionId || get().lockState !== "held") {
      return;
    }
    try {
      const response = await acquireOrRenewLock(client, currentSessionId);
      set(withLockAcquired(get(), response));
      scheduleHeartbeat();
    } catch (error) {
      if (
        error instanceof ApiClientError &&
        (error.code === "LOCK_CONFLICT" || error.code === "FORBIDDEN")
      ) {
        set(withLockLost(get(), "编辑锁已丢失,以下修改未保存"));
        return;
      }
      // 心跳请求本身的瞬时网络错误:不提前判定丢锁,按心跳间隔重试。
      scheduleHeartbeat();
    }
  }

  function scheduleFlush(delayMs: number) {
    saveScheduler.schedule(() => {
      void flush();
    }, delayMs);
  }

  async function flush() {
    const state = get();
    if (
      !client ||
      state.lockState !== "held" ||
      !state.revisionId ||
      !state.lockToken ||
      state.version === null
    ) {
      return;
    }
    const submittable = selectSubmittableOperations(state);
    if (submittable.length === 0) {
      return;
    }

    const operationIds = submittable.map((op) => op.operationId);
    set(withSaveStarted(get()));

    try {
      const response = await submitFeatureOperations(client, state.revisionId, state.lockToken, {
        expectedVersion: state.version,
        operations: submittable,
      });
      networkErrorAttempt = 0;
      set(withSaveSucceeded(get(), response, operationIds));
      if (selectSubmittableOperations(get()).length > 0) {
        scheduleFlush(SAVE_THROTTLE_MS);
      }
      return;
    } catch (error) {
      if (!(error instanceof ApiClientError)) {
        throw error;
      }
      await handleFlushError(error, state.revisionId, operationIds);
    }
  }

  async function handleFlushError(
    error: ApiClientError,
    revisionId: string,
    operationIds: string[],
  ) {
    if (error.code === "LOCK_CONFLICT") {
      if (!client || !currentSessionId) {
        return;
      }
      try {
        const lockResponse = await acquireOrRenewLock(client, currentSessionId);
        set(withLockAcquired(get(), lockResponse));
        scheduleFlush(SAVE_THROTTLE_MS);
      } catch {
        set(withLockLost(get(), "编辑锁已丢失,以下修改未保存"));
      }
      return;
    }

    if (error.code === "REVISION_CONFLICT") {
      if (!client) {
        return;
      }
      const [revision, features] = await Promise.all([
        getRevision(client, revisionId),
        listFeatures(client, revisionId),
      ]);
      set(withRevisionRefreshed(get(), revision, features));
      scheduleFlush(SAVE_THROTTLE_MS);
      return;
    }

    if (error.code === "FEATURE_VALIDATION_ERROR" || error.code === "FEATURE_CONFLICT") {
      set(withBatchBlocked(get(), operationIds, describeApiError(error)));
      return;
    }

    // NETWORK_ERROR 及其它未特殊处理的错误码:指数退避后重试整批。
    networkErrorAttempt += 1;
    set(withSaveNetworkError(get(), describeApiError(error)));
    scheduleFlush(networkRetryDelay(networkErrorAttempt));
  }

  return {
    ...initialRevisionState,

    async initialize(sessionId, token) {
      client = new ApiClient({ token });
      currentSessionId = sessionId;
      networkErrorAttempt = 0;
      set(withAcquiring(get()));

      try {
        const lockResponse = await acquireOrRenewLock(client, sessionId);
        set(withLockAcquired(get(), lockResponse));
        scheduleHeartbeat();
        const features = await listFeatures(client, lockResponse.revisionId);
        set(withFeaturesLoaded(get(), features));
      } catch (error) {
        if (error instanceof ApiClientError) {
          set(withLockUnavailable(get(), describeApiError(error)));
          return;
        }
        throw error;
      }
    },

    teardown() {
      saveScheduler.cancel();
      heartbeatScheduler.cancel();
      const state = get();
      if (client && state.revisionId && state.lockToken && state.lockState === "held") {
        void releaseLock(client, state.revisionId, state.lockToken);
      }
      client = null;
      currentSessionId = null;
      networkErrorAttempt = 0;
      set(initialRevisionState);
    },

    enqueueOperation(operation) {
      set(withOperationEnqueued(get(), operation));
      scheduleFlush(SAVE_THROTTLE_MS);
    },
  };
});
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/useRevisionStore.test.ts`
Expected: PASS(6 tests)。

- [ ] **Step 5: 全量前端测试 + typecheck 回归检查**

Run: `pnpm --filter studio-web run test && pnpm --filter studio-web run typecheck`
Expected: 全部通过,无回归。

- [ ] **Step 6: Commit**

```bash
git add apps/studio-web/src/revision-store/useRevisionStore.ts \
  apps/studio-web/src/revision-store/useRevisionStore.test.ts
git commit -m "feat(studio-web): revision-store 编辑锁生命周期与自动保存循环"
```

---

### Task 4: 点云拾取 —— pickGround 与 pickRay

**Files:**
- Create: `apps/studio-web/src/point-cloud-runtime/pickGround.ts`
- Create: `apps/studio-web/src/point-cloud-runtime/pickGround.test.ts`
- Create: `apps/studio-web/src/scene-renderer/pickRay.ts`
- Create: `apps/studio-web/src/scene-renderer/pickRay.test.ts`

**Interfaces:**
- Consumes: `@pnext/three-loader` 的 `PointCloudOctree`(`pick(renderer, camera, ray, params?)` 方法,返回 `PickPoint | null`,`PickPoint` 形状为 `{position?: Vector3, normal?: Vector3, pointCloud?: PointCloudOctree}`);`three` 的 `Camera`/`Raycaster`/`Vector2`/`WebGLRenderer`。
- Produces: `pickGround(pointCloud, renderer, camera, ray): GroundPickResult`(`GroundPickResult = {confident: true, position, normal} | {confident: false}`)——Task 7 的 `SceneCanvas.tsx` 点击处理器调用。`rayFromClientPoint(camera, canvasElement, clientX, clientY): Ray`——Task 7 用它把鼠标点击的屏幕坐标转换成拾取用的世界射线,再传给 `pickGround`。

- [ ] **Step 1: 写失败测试(RED)—— `pickGround.test.ts`**

```typescript
import { Ray, Vector3 } from "three";
import { describe, expect, it, vi } from "vitest";
import type { PointCloudOctree } from "@pnext/three-loader";
import { pickGround } from "./pickGround.js";

function fakePointCloud(pickResult: unknown): PointCloudOctree {
  return { pick: vi.fn().mockReturnValue(pickResult) } as unknown as PointCloudOctree;
}

describe("pickGround", () => {
  it("returns confident:true with position/normal when the pick hits a point", () => {
    const pointCloud = fakePointCloud({
      position: new Vector3(1, 2, 3),
      normal: new Vector3(0, 0, 1),
    });

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({
      confident: true,
      position: { x: 1, y: 2, z: 3 },
      normal: { x: 0, y: 0, z: 1 },
    });
  });

  it("returns confident:true with normal:null when the hit has no normal", () => {
    const pointCloud = fakePointCloud({ position: new Vector3(1, 2, 3) });

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: true, position: { x: 1, y: 2, z: 3 }, normal: null });
  });

  it("returns confident:false when pick() misses (returns null)", () => {
    const pointCloud = fakePointCloud(null);

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: false });
  });

  it("returns confident:false when pick() returns a hit without a position", () => {
    const pointCloud = fakePointCloud({});

    const result = pickGround(pointCloud, {} as never, {} as never, new Ray());

    expect(result).toEqual({ confident: false });
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/point-cloud-runtime/pickGround.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `pickGround.ts`**

```typescript
import type { Camera, Ray, WebGLRenderer } from "three";
import type { PointCloudOctree } from "@pnext/three-loader";

export interface GroundPick {
  confident: true;
  position: { x: number; y: number; z: number };
  normal: { x: number; y: number; z: number } | null;
}

export interface GroundMiss {
  confident: false;
}

export type GroundPickResult = GroundPick | GroundMiss;

/**
 * 封装 PointCloudOctree.pick() 的 MVP 贴地判定:命中即可信,不做密度/法线级检测
 * (子阶段 A 的简化判据,demo fixture 本身是稀疏合成点云,精细算法留待后续子阶段——
 * 见 M1-3a 设计规格"范围边界")。未命中或命中结果缺少 position 都视为不可信,
 * 调用方必须据此阻止创建对象,不得虚构 Z 值。
 */
export function pickGround(
  pointCloud: PointCloudOctree,
  renderer: WebGLRenderer,
  camera: Camera,
  ray: Ray,
): GroundPickResult {
  const hit = pointCloud.pick(renderer, camera, ray);
  if (!hit || !hit.position) {
    return { confident: false };
  }
  return {
    confident: true,
    position: { x: hit.position.x, y: hit.position.y, z: hit.position.z },
    normal: hit.normal ? { x: hit.normal.x, y: hit.normal.y, z: hit.normal.z } : null,
  };
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/point-cloud-runtime/pickGround.test.ts`
Expected: PASS(4 tests)。

- [ ] **Step 5: 写失败测试(RED)—— `pickRay.test.ts`**

```typescript
import { PerspectiveCamera, Vector3 } from "three";
import { describe, expect, it } from "vitest";
import { rayFromClientPoint } from "./pickRay.js";

function fakeCanvas(rect: Partial<DOMRect>): HTMLCanvasElement {
  const canvas = document.createElement("canvas");
  canvas.getBoundingClientRect = () =>
    ({ left: 0, top: 0, width: 800, height: 600, ...rect }) as DOMRect;
  return canvas;
}

describe("rayFromClientPoint", () => {
  it("a click at the canvas center points roughly along the camera's forward direction", () => {
    const camera = new PerspectiveCamera(60, 800 / 600, 0.1, 1000);
    camera.position.set(0, 0, 10);
    camera.lookAt(0, 0, 0);
    camera.updateMatrixWorld();
    const canvas = fakeCanvas({});

    const ray = rayFromClientPoint(camera, canvas, 400, 300);

    const forward = new Vector3(0, 0, -1).applyQuaternion(camera.quaternion).normalize();
    expect(ray.direction.dot(forward)).toBeGreaterThan(0.99);
  });

  it("a click at the top-left corner produces a different direction than the center", () => {
    const camera = new PerspectiveCamera(60, 800 / 600, 0.1, 1000);
    camera.position.set(0, 0, 10);
    camera.lookAt(0, 0, 0);
    camera.updateMatrixWorld();
    const canvas = fakeCanvas({});

    const center = rayFromClientPoint(camera, canvas, 400, 300);
    const corner = rayFromClientPoint(camera, canvas, 0, 0);

    expect(corner.direction.equals(center.direction)).toBe(false);
  });
});
```

- [ ] **Step 6: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/scene-renderer/pickRay.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 7: 创建 `pickRay.ts`**

```typescript
import { type Camera, type Ray, Raycaster, Vector2 } from "three";

/**
 * 把鼠标点击的屏幕坐标(clientX/clientY)转换成 NDC,再用 Three.js 内置 Raycaster
 * 求出世界空间射线——不自己实现射线数学,复用 Raycaster.setFromCamera。
 */
export function rayFromClientPoint(
  camera: Camera,
  canvas: HTMLCanvasElement,
  clientX: number,
  clientY: number,
): Ray {
  const rect = canvas.getBoundingClientRect();
  const ndc = new Vector2(
    ((clientX - rect.left) / rect.width) * 2 - 1,
    -((clientY - rect.top) / rect.height) * 2 + 1,
  );
  const raycaster = new Raycaster();
  raycaster.setFromCamera(ndc, camera);
  return raycaster.ray;
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/scene-renderer/pickRay.test.ts`
Expected: PASS(2 tests)。

- [ ] **Step 9: Commit**

```bash
git add apps/studio-web/src/point-cloud-runtime/pickGround.ts \
  apps/studio-web/src/point-cloud-runtime/pickGround.test.ts \
  apps/studio-web/src/scene-renderer/pickRay.ts \
  apps/studio-web/src/scene-renderer/pickRay.test.ts
git commit -m "feat(studio-web): 点云贴地拾取(pickGround)与屏幕坐标转射线(pickRay)"
```

---

### Task 5: editor-tools —— 工具状态机、WAYPOINT 操作构造、工具栏

**Files:**
- Create: `apps/studio-web/src/editor-tools/toolStore.ts`
- Create: `apps/studio-web/src/editor-tools/toolStore.test.ts`
- Create: `apps/studio-web/src/editor-tools/waypointOperations.ts`
- Create: `apps/studio-web/src/editor-tools/waypointOperations.test.ts`
- Create: `apps/studio-web/src/editor-tools/ToolBar.tsx`
- Create: `apps/studio-web/src/editor-tools/ToolBar.test.tsx`

**Interfaces:**
- Consumes: `@hdmap/contracts` 的 `EditOperationInput`。
- Produces: `useToolStore`(Zustand,状态 `mode: "select" | "create-waypoint"`、`selectedFeatureId`、`draft: {featureId, position} | null`、`pickError: string | null`,动作 `setMode`/`selectFeature`/`startDraft`/`clearDraft`/`setPickError`)——Task 7(`SceneCanvas.tsx`)与 Task 6(`FeatureInspectorPanel.tsx`)都读写这个 store。`buildCreateWaypointOperation`/`buildUpdateWaypointOperation`/`buildDeleteFeatureOperation`(纯函数,返回 `EditOperationInput`)——Task 6 调用它们构造要 `enqueueOperation` 的操作。`ToolBar` 组件——Task 8 的 `App.tsx` 渲染它。

- [ ] **Step 1: 写失败测试(RED)—— `toolStore.test.ts`**

```typescript
import { act } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { useToolStore } from "./toolStore.js";

describe("useToolStore", () => {
  afterEach(() => {
    act(() => {
      useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    });
  });

  it("defaults to select mode with nothing selected or drafted", () => {
    const state = useToolStore.getState();
    expect(state.mode).toBe("select");
    expect(state.selectedFeatureId).toBeNull();
    expect(state.draft).toBeNull();
  });

  it("setMode switches mode and clears selection/draft/pickError", () => {
    act(() => {
      useToolStore.getState().selectFeature("f1");
      useToolStore.getState().setMode("create-waypoint");
    });
    expect(useToolStore.getState().mode).toBe("create-waypoint");
    expect(useToolStore.getState().selectedFeatureId).toBeNull();
  });

  it("startDraft stores the draft and clears any pick error", () => {
    act(() => {
      useToolStore.getState().setPickError("上一次失败");
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
    });
    expect(useToolStore.getState().draft).toEqual({
      featureId: "f1",
      position: { x: 1, y: 2, z: 0 },
    });
    expect(useToolStore.getState().pickError).toBeNull();
  });

  it("clearDraft removes the draft", () => {
    act(() => {
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
      useToolStore.getState().clearDraft();
    });
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("selectFeature sets selectedFeatureId (or clears it with null)", () => {
    act(() => {
      useToolStore.getState().selectFeature("f2");
    });
    expect(useToolStore.getState().selectedFeatureId).toBe("f2");

    act(() => {
      useToolStore.getState().selectFeature(null);
    });
    expect(useToolStore.getState().selectedFeatureId).toBeNull();
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/toolStore.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `toolStore.ts`**

```typescript
import { create } from "zustand";

export type ToolMode = "select" | "create-waypoint";

export interface PendingWaypointDraft {
  featureId: string;
  position: { x: number; y: number; z: number };
}

interface ToolStoreState {
  mode: ToolMode;
  selectedFeatureId: string | null;
  /** 拾取成功、等待表单确认的临时 WAYPOINT。 */
  draft: PendingWaypointDraft | null;
  /** 拾取失败(pickGround confident:false)时的用户提示。 */
  pickError: string | null;
  setMode: (mode: ToolMode) => void;
  selectFeature: (featureId: string | null) => void;
  startDraft: (draft: PendingWaypointDraft) => void;
  clearDraft: () => void;
  setPickError: (message: string | null) => void;
}

/**
 * 编辑工具的纯 UI 状态(工具模式、选中对象、待确认草稿),与 revision-store 分离——
 * CLAUDE.md 模块边界:editor-tools 不直接改数据库模型,revision-store 不混入相机/
 * 场景对象;这个 store 只管"用户正在做什么",不管"服务端状态是什么"。
 */
export const useToolStore = create<ToolStoreState>((set) => ({
  mode: "select",
  selectedFeatureId: null,
  draft: null,
  pickError: null,
  setMode: (mode) => set({ mode, selectedFeatureId: null, draft: null, pickError: null }),
  selectFeature: (selectedFeatureId) => set({ selectedFeatureId }),
  startDraft: (draft) => set({ draft, pickError: null }),
  clearDraft: () => set({ draft: null }),
  setPickError: (pickError) => set({ pickError }),
}));
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/toolStore.test.ts`
Expected: PASS(5 tests)。

- [ ] **Step 5: 写失败测试(RED)—— `waypointOperations.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import {
  buildCreateWaypointOperation,
  buildDeleteFeatureOperation,
  buildUpdateWaypointOperation,
} from "./waypointOperations.js";

const position = { x: 1.5, y: 2.5, z: 0.25 };
const values = { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 };

describe("waypointOperations", () => {
  it("buildCreateWaypointOperation produces a CREATE_FEATURE op matching the backend structural validator", () => {
    const op = buildCreateWaypointOperation("op-1", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-1",
      type: "CREATE_FEATURE",
      payload: {
        featureId: "feature-1",
        featureType: "WAYPOINT",
        geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
        properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
      },
    });
  });

  it("buildUpdateWaypointOperation produces an UPDATE_FEATURE op without featureType", () => {
    const op = buildUpdateWaypointOperation("op-2", "feature-1", position, values);

    expect(op).toEqual({
      operationId: "op-2",
      type: "UPDATE_FEATURE",
      payload: {
        featureId: "feature-1",
        geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
        properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
      },
    });
  });

  it("buildDeleteFeatureOperation produces a DELETE_FEATURE op with just the featureId", () => {
    const op = buildDeleteFeatureOperation("op-3", "feature-1");

    expect(op).toEqual({
      operationId: "op-3",
      type: "DELETE_FEATURE",
      payload: { featureId: "feature-1" },
    });
  });
});
```

- [ ] **Step 6: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/waypointOperations.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 7: 创建 `waypointOperations.ts`**

```typescript
import type { EditOperationInput } from "@hdmap/contracts";

export interface WaypointFormValues {
  taskType: string;
  label: string;
  headingDeg: number;
}

export interface GroundPosition {
  x: number;
  y: number;
  z: number;
}

/**
 * 构造符合后端 FeatureStructuralValidator 要求的 WAYPOINT 操作 payload
 * (geometry.type==="Point"、coordinates 为 [x,y,z] 三元组;properties 含
 * taskType/label/headingDeg,见 M1-3a 设计规格"与后端契约的对应关系")。
 * 纯函数,不发起任何 I/O——operationId/featureId 由调用方生成并传入,保证
 * "同一个 operationId 固定不变"这个幂等前提在调用点就已经成立。
 */
export function buildCreateWaypointOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: WaypointFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "CREATE_FEATURE",
    payload: {
      featureId,
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: { taskType: values.taskType, label: values.label, headingDeg: values.headingDeg },
    },
  };
}

export function buildUpdateWaypointOperation(
  operationId: string,
  featureId: string,
  position: GroundPosition,
  values: WaypointFormValues,
): EditOperationInput {
  return {
    operationId,
    type: "UPDATE_FEATURE",
    payload: {
      featureId,
      geometry: { type: "Point", coordinates: [position.x, position.y, position.z] },
      properties: { taskType: values.taskType, label: values.label, headingDeg: values.headingDeg },
    },
  };
}

export function buildDeleteFeatureOperation(
  operationId: string,
  featureId: string,
): EditOperationInput {
  return { operationId, type: "DELETE_FEATURE", payload: { featureId } };
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/waypointOperations.test.ts`
Expected: PASS(3 tests)。

- [ ] **Step 9: 写失败测试(RED)—— `ToolBar.test.tsx`**

```typescript
import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { ToolBar } from "./ToolBar.js";
import { useToolStore } from "./toolStore.js";

describe("ToolBar", () => {
  afterEach(() => {
    cleanup();
    act(() => {
      useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    });
  });

  it("renders select and create-waypoint buttons, select active by default", () => {
    render(<ToolBar />);
    expect(screen.getByRole("button", { name: "选择" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "创建任务点" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
  });

  it("clicking 创建任务点 switches the tool store mode", async () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建任务点" }).click();
    expect(useToolStore.getState().mode).toBe("create-waypoint");
  });

  it("shows the pick error as an alert when set", () => {
    act(() => {
      useToolStore.getState().setPickError("无法确定落点");
    });
    render(<ToolBar />);
    expect(screen.getByRole("alert")).toHaveTextContent("无法确定落点");
  });
});
```

- [ ] **Step 10: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/ToolBar.test.tsx`
Expected: FAIL(模块不存在)。

- [ ] **Step 11: 创建 `ToolBar.tsx`**

```tsx
import { useToolStore } from "./toolStore.js";

/** 编辑工具栏:选择 / 创建任务点(子阶段 A 仅 WAYPOINT,子阶段 B 在这里追加其它工具)。 */
export function ToolBar() {
  const mode = useToolStore((state) => state.mode);
  const setMode = useToolStore((state) => state.setMode);
  const pickError = useToolStore((state) => state.pickError);

  return (
    <div data-testid="tool-bar">
      <button type="button" aria-pressed={mode === "select"} onClick={() => setMode("select")}>
        选择
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-waypoint"}
        onClick={() => setMode("create-waypoint")}
      >
        创建任务点
      </button>
      {pickError ? <div role="alert">{pickError}</div> : null}
    </div>
  );
}
```

- [ ] **Step 12: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/editor-tools/ToolBar.test.tsx`
Expected: PASS(3 tests)。

- [ ] **Step 13: Commit**

```bash
git add apps/studio-web/src/editor-tools/
git commit -m "feat(studio-web): editor-tools 工具状态机、WAYPOINT 操作构造、工具栏"
```

---

### Task 6: feature-inspector —— WAYPOINT 属性表单与检查器面板

**Files:**
- Create: `apps/studio-web/src/feature-inspector/WaypointForm.tsx`
- Create: `apps/studio-web/src/feature-inspector/WaypointForm.test.tsx`
- Create: `apps/studio-web/src/feature-inspector/FeatureInspectorPanel.tsx`
- Create: `apps/studio-web/src/feature-inspector/FeatureInspectorPanel.test.tsx`

**Interfaces:**
- Consumes: Task 5 的 `useToolStore`、`buildCreateWaypointOperation`/`buildUpdateWaypointOperation`/`buildDeleteFeatureOperation`;Task 3 的 `useRevisionStore`/`selectEffectiveFeatures`。
- Produces: `WaypointForm`(受控表单组件,`mode: "create" | "edit"`)、`FeatureInspectorPanel`(容器组件,读 `useToolStore`/`useRevisionStore`,渲染对应模式的 `WaypointForm` 或不渲染)——Task 8 的 `App.tsx` 渲染 `<FeatureInspectorPanel />`。

- [ ] **Step 1: 写失败测试(RED)—— `WaypointForm.test.tsx`**

```typescript
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { WaypointForm } from "./WaypointForm.js";

describe("WaypointForm", () => {
  afterEach(cleanup);

  it("blocks submit and shows a validation message when required fields are missing", () => {
    const onSubmit = vi.fn();
    render(
      <WaypointForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />,
    );

    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent(/任务类型|名称|航向/);
  });

  it("submits parsed values once required fields are filled", () => {
    const onSubmit = vi.fn();
    render(
      <WaypointForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />,
    );

    fireEvent.change(screen.getByLabelText("任务类型"), { target: { value: "PATROL_POINT" } });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "gate-1" } });
    fireEvent.change(screen.getByLabelText("航向角(度)"), { target: { value: "90" } });
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).toHaveBeenCalledWith({ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 });
  });

  it("does not clear user input when a server errorMessage is shown", () => {
    render(
      <WaypointForm
        mode="edit"
        initialValues={{ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 }}
        errorMessage="对象属性或几何不合法"
        onSubmit={() => {}}
        onCancel={() => {}}
      />,
    );

    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "changed-by-user" } });

    expect(screen.getByRole("alert")).toHaveTextContent("对象属性或几何不合法");
    expect(screen.getByLabelText("名称")).toHaveValue("changed-by-user");
  });

  it("edit mode shows a delete button that requires confirmation before calling onDelete", () => {
    const onDelete = vi.fn();
    render(
      <WaypointForm
        mode="edit"
        initialValues={{ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 }}
        errorMessage={null}
        onSubmit={() => {}}
        onCancel={() => {}}
        onDelete={onDelete}
      />,
    );

    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    expect(onDelete).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/feature-inspector/WaypointForm.test.tsx`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `WaypointForm.tsx`**

```tsx
import { useState, type FormEvent } from "react";

export const WAYPOINT_TASK_TYPES = [
  { value: "PATROL_POINT", label: "巡更点" },
  { value: "PHOTO_POINT", label: "拍照点" },
  { value: "GATE_POINT", label: "门岗" },
] as const;

export interface WaypointFormValues {
  taskType: string;
  label: string;
  headingDeg: number;
}

interface WaypointFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<WaypointFormValues>;
  /** 提交失败(FEATURE_VALIDATION_ERROR/FEATURE_CONFLICT 等)时展示,不清空用户输入。 */
  errorMessage: string | null;
  onSubmit: (values: WaypointFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

const DEFAULT_VALUES: WaypointFormValues = { taskType: "", label: "", headingDeg: 0 };

/**
 * WAYPOINT 属性表单:taskType(枚举下拉)/label(文本)/headingDeg(数值)。
 * 表单值是组件内部状态,不受父组件的提交结果驱动重置——服务端校验失败时
 * (errorMessage 非空)必须保留用户已经填写的内容,不能替用户清空重填。
 */
export function WaypointForm({
  mode,
  initialValues,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
}: WaypointFormProps) {
  const [values, setValues] = useState<WaypointFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!values.taskType || !values.label.trim() || !Number.isFinite(values.headingDeg)) {
      setValidationError("请填写任务类型、名称与航向角");
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <form data-testid="waypoint-form" onSubmit={handleSubmit}>
      <label>
        任务类型
        <select
          value={values.taskType}
          onChange={(event) => setValues((v) => ({ ...v, taskType: event.target.value }))}
        >
          <option value="">请选择</option>
          {WAYPOINT_TASK_TYPES.map((t) => (
            <option key={t.value} value={t.value}>
              {t.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        名称
        <input
          value={values.label}
          onChange={(event) => setValues((v) => ({ ...v, label: event.target.value }))}
        />
      </label>
      <label>
        航向角(度)
        <input
          type="number"
          value={values.headingDeg}
          onChange={(event) => setValues((v) => ({ ...v, headingDeg: Number(event.target.value) }))}
        />
      </label>
      {validationError ? <div role="alert">{validationError}</div> : null}
      {errorMessage ? <div role="alert">{errorMessage}</div> : null}
      <button type="submit">{mode === "create" ? "确认创建" : "保存"}</button>
      <button type="button" onClick={onCancel}>
        取消
      </button>
      {mode === "edit" && onDelete ? (
        confirmingDelete ? (
          <span>
            确认删除?
            <button type="button" onClick={onDelete}>
              确认
            </button>
            <button type="button" onClick={() => setConfirmingDelete(false)}>
              取消
            </button>
          </span>
        ) : (
          <button type="button" onClick={() => setConfirmingDelete(true)}>
            删除
          </button>
        )
      ) : null}
    </form>
  );
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/feature-inspector/WaypointForm.test.tsx`
Expected: PASS(4 tests)。

- [ ] **Step 5: 写失败测试(RED)—— `FeatureInspectorPanel.test.tsx`**

```typescript
import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { SemanticFeature } from "@hdmap/contracts";
import { FeatureInspectorPanel } from "./FeatureInspectorPanel.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { initialRevisionState } from "../revision-store/revisionReducers.js";

function resetStores() {
  act(() => {
    useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    useRevisionStore.setState({ ...initialRevisionState, revisionId: "rev-1", version: 0 });
  });
}

describe("FeatureInspectorPanel", () => {
  afterEach(() => {
    cleanup();
    resetStores();
  });

  it("renders nothing when there is no draft and no selection", () => {
    resetStores();
    render(<FeatureInspectorPanel />);
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();
  });

  it("renders a create form for a pending draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("waypoint-form")).toBeInTheDocument();

    act(() => {
      screen.getByLabelText("任务类型").dispatchEvent(new Event("focus"));
    });
    (screen.getByLabelText("任务类型") as HTMLSelectElement).value = "PATROL_POINT";
    (screen.getByLabelText("名称") as HTMLInputElement).value = "gate-1";
    screen.getByLabelText("任务类型").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByLabelText("名称").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(pending[0]?.operation.type).toBe("CREATE_FEATURE");
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("renders an edit form pre-filled from the selected WAYPOINT feature", () => {
    resetStores();
    const feature = {
      id: "f2",
      revisionId: "rev-1",
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "existing", headingDeg: 45 },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("f2");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByLabelText("名称")).toHaveValue("existing");
  });
});
```

- [ ] **Step 6: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/feature-inspector/FeatureInspectorPanel.test.tsx`
Expected: FAIL(模块不存在)。

- [ ] **Step 7: 创建 `FeatureInspectorPanel.tsx`**

```tsx
import { useMemo } from "react";
import type { SemanticFeature } from "@hdmap/contracts";
import { useToolStore } from "../editor-tools/toolStore.js";
import {
  buildCreateWaypointOperation,
  buildDeleteFeatureOperation,
  buildUpdateWaypointOperation,
  type WaypointFormValues,
} from "../editor-tools/waypointOperations.js";
import { selectEffectiveFeatures, useRevisionStore } from "../revision-store/useRevisionStore.js";
import { WaypointForm } from "./WaypointForm.js";

interface WaypointGeometry {
  coordinates: [number, number, number];
}

/**
 * 拾取产生待确认的新对象、或选中了一个已有 WAYPOINT 时展示对应属性表单;
 * 两者都没有时不渲染任何内容。子阶段 A 只有 WAYPOINT 一种类型,子阶段 B
 * 在这里按 featureType 分派到不同的表单组件。
 */
export function FeatureInspectorPanel() {
  const draft = useToolStore((state) => state.draft);
  const selectedFeatureId = useToolStore((state) => state.selectedFeatureId);
  const clearDraft = useToolStore((state) => state.clearDraft);
  const setMode = useToolStore((state) => state.setMode);
  const selectFeature = useToolStore((state) => state.selectFeature);

  const enqueueOperation = useRevisionStore((state) => state.enqueueOperation);
  const features = useRevisionStore(selectEffectiveFeatures);
  const pendingOperations = useRevisionStore((state) => state.pendingOperations);

  const selectedFeature: SemanticFeature | null = useMemo(
    () => features.find((f) => f.id === selectedFeatureId && f.featureType === "WAYPOINT") ?? null,
    [features, selectedFeatureId],
  );

  if (draft) {
    return (
      <WaypointForm
        mode="create"
        errorMessage={null}
        onSubmit={(values: WaypointFormValues) => {
          enqueueOperation(
            buildCreateWaypointOperation(crypto.randomUUID(), draft.featureId, draft.position, values),
          );
          clearDraft();
          setMode("select");
          selectFeature(draft.featureId);
        }}
        onCancel={clearDraft}
      />
    );
  }

  if (selectedFeature) {
    const geometry = selectedFeature.geometry as unknown as WaypointGeometry;
    const properties = selectedFeature.properties as unknown as Partial<WaypointFormValues>;
    const blockedOp = pendingOperations.find(
      (p) =>
        p.blocked &&
        (p.operation.payload as unknown as { featureId?: string }).featureId === selectedFeature.id,
    );

    return (
      <WaypointForm
        mode="edit"
        initialValues={properties}
        errorMessage={blockedOp?.errorMessage ?? null}
        onSubmit={(values) => {
          const [x, y, z] = geometry.coordinates;
          enqueueOperation(
            buildUpdateWaypointOperation(crypto.randomUUID(), selectedFeature.id, { x, y, z }, values),
          );
        }}
        onCancel={() => selectFeature(null)}
        onDelete={() => {
          enqueueOperation(buildDeleteFeatureOperation(crypto.randomUUID(), selectedFeature.id));
          selectFeature(null);
        }}
      />
    );
  }

  return null;
}
```

- [ ] **Step 8: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/feature-inspector/FeatureInspectorPanel.test.tsx`
Expected: PASS(3 tests)。

- [ ] **Step 9: 全量前端测试 + typecheck 回归检查**

Run: `pnpm --filter studio-web run test && pnpm --filter studio-web run typecheck`
Expected: 全部通过,无回归。

- [ ] **Step 10: Commit**

```bash
git add apps/studio-web/src/feature-inspector/
git commit -m "feat(studio-web): feature-inspector WAYPOINT 表单与检查器面板"
```

---

### Task 7: scene-renderer —— WAYPOINT marker 渲染与画布点击桥接

**Files:**
- Create: `apps/studio-web/src/scene-renderer/WaypointMarker.ts`
- Create: `apps/studio-web/src/scene-renderer/WaypointMarker.test.ts`
- Modify: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`

**Interfaces:**
- Consumes: Task 4 的 `pickGround`/`rayFromClientPoint`;Task 5 的 `useToolStore`;Task 3 的 `useRevisionStore`/`selectEffectiveFeatures`。
- Produces: `buildWaypointMarker(feature, selected): Group`——本任务内 `SceneCanvas.tsx` 使用。`SceneCanvas` 的对外 props 不变(仍是 `{manifest}`),点击行为、marker 渲染都是内部实现细节,不影响 Task 8 对它的调用方式。

**注意:** 沿用既有约定(`SceneCanvas.tsx` 文件头注释已说明),本任务不给 `SceneCanvas.tsx` 写 Vitest 组件测试——它依赖真实 `WebGLRenderer`,jsdom 没有 WebGL 上下文。渲染与点击交互的正确性由 Task 9 的 Playwright e2e 覆盖。

- [ ] **Step 1: 写失败测试(RED)—— `WaypointMarker.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import type { SemanticFeature } from "@hdmap/contracts";
import { buildWaypointMarker } from "./WaypointMarker.js";

function waypoint(overrides: Partial<SemanticFeature> = {}): SemanticFeature {
  return {
    id: "f1",
    revisionId: "rev-1",
    featureType: "WAYPOINT",
    geometry: { type: "Point", coordinates: [1.5, 2.5, 0.25] },
    properties: { taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 },
    createdAt: "x",
    updatedAt: "x",
    ...overrides,
  } as SemanticFeature;
}

describe("buildWaypointMarker", () => {
  it("positions the marker group at the feature's coordinates", () => {
    const group = buildWaypointMarker(waypoint(), false);
    expect(group.position.x).toBeCloseTo(1.5);
    expect(group.position.y).toBeCloseTo(2.5);
    expect(group.position.z).toBeCloseTo(0.25);
  });

  it("tags userData.featureId for click-to-select raycasting", () => {
    const group = buildWaypointMarker(waypoint(), false);
    expect(group.userData.featureId).toBe("f1");
  });

  it("uses a different material color when selected", () => {
    const unselected = buildWaypointMarker(waypoint(), false);
    const selected = buildWaypointMarker(waypoint(), true);
    const unselectedMesh = unselected.children[0] as import("three").Mesh;
    const selectedMesh = selected.children[0] as import("three").Mesh;
    const unselectedMaterial = unselectedMesh.material as import("three").MeshBasicMaterial;
    const selectedMaterial = selectedMesh.material as import("three").MeshBasicMaterial;
    expect(selectedMaterial.color.getHex()).not.toBe(unselectedMaterial.color.getHex());
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/scene-renderer/WaypointMarker.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `WaypointMarker.ts`**

```typescript
import { ConeGeometry, Group, Mesh, MeshBasicMaterial } from "three";
import type { SemanticFeature } from "@hdmap/contracts";

const MARKER_COLOR = 0x2f8f4e;
const SELECTED_COLOR = 0xffa500;
const MARKER_RADIUS = 0.3;
const MARKER_HEIGHT = 0.8;

interface WaypointGeometry {
  coordinates: [number, number, number];
}

interface WaypointProperties {
  headingDeg?: number;
}

/**
 * WAYPOINT 占位几何体:一个朝向 headingDeg 的圆锥(锥尖指示航向),不追求写实模型
 * ——子阶段 A 只验证协议闭环("拾取 → 贴地 → 建对象 → 提交 → 保存"),精细模型
 * 留待后续子阶段。group.userData.featureId 供 SceneCanvas 的点击拾取用
 * Raycaster.intersectObjects 命中后回查 featureId。
 */
export function buildWaypointMarker(feature: SemanticFeature, selected: boolean): Group {
  const geometry = feature.geometry as unknown as WaypointGeometry;
  const properties = feature.properties as unknown as WaypointProperties;
  const [x, y, z] = geometry.coordinates;
  const headingDeg = properties.headingDeg ?? 0;

  const mesh = new Mesh(
    new ConeGeometry(MARKER_RADIUS, MARKER_HEIGHT, 8),
    new MeshBasicMaterial({ color: selected ? SELECTED_COLOR : MARKER_COLOR }),
  );
  // ConeGeometry 默认沿 +Y 轴,先转到水平(+X)再按 headingDeg 绕 Z 轴转向,
  // 使锥尖在 XY 平面上指示航向;点云坐标系 Z 轴朝上。
  mesh.rotation.x = Math.PI / 2;
  mesh.rotation.z = (headingDeg * Math.PI) / 180;

  const group = new Group();
  group.add(mesh);
  group.position.set(x, y, z);
  group.userData.featureId = feature.id;
  return group;
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/scene-renderer/WaypointMarker.test.ts`
Expected: PASS(3 tests)。

- [ ] **Step 5: 修改 `SceneCanvas.tsx`,整体替换为以下内容(新增点击桥接、marker 同步 effect,场景/相机/渲染循环主体逻辑不变)**

```tsx
import { useEffect, useRef, useState } from "react";
import {
  AxesHelper,
  Group,
  type Object3D,
  PerspectiveCamera,
  Raycaster,
  Scene,
  WebGLRenderer,
} from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Potree, type PointCloudOctree } from "@pnext/three-loader";
import type { ChunkManifest } from "@hdmap/contracts";
import { computeResetView, computeTrajectoryFocusView } from "./cameraControls.js";
import { buildTrajectoryLine, trajectoryPositions } from "./TrajectoryLine.js";
import { buildWaypointMarker } from "./WaypointMarker.js";
import { rayFromClientPoint } from "./pickRay.js";
import { loadPointCloudOctree } from "../point-cloud-runtime/loadPointCloudOctree.js";
import { planOctree } from "../point-cloud-runtime/octreeAdapter.js";
import { pickGround } from "../point-cloud-runtime/pickGround.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { selectEffectiveFeatures, useRevisionStore } from "../revision-store/useRevisionStore.js";

interface SceneCanvasProps {
  manifest: ChunkManifest;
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

/**
 * Three.js 场景/相机/渲染循环的挂载点(M0-4 只读基础 + M1-3a 编辑桥接)。
 * 点云用 Task 7(M0-4)的编排逻辑异步加载,每帧调用 potree.updatePointClouds()
 * 驱动视锥剔除与可见性调度。Home 复位到点云整体包围盒视角,R 聚焦轨迹。
 *
 * M1-3a 新增:画布点击在 create-waypoint 工具模式下对点云做贴地拾取
 * (pickGround),在 select 模式下对 markerGroup 做精确拾取选中已有 WAYPOINT;
 * marker 渲染由第二个 useEffect 同步(依赖 revision-store 的有效对象列表与
 * toolStore 的选中态),不重建场景/相机/渲染器——重建会丢失用户当前的相机视角。
 *
 * 不写 Vitest 组件测试:依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文。
 * 渲染与点击交互正确性由 Task 9 的 Playwright e2e 覆盖。
 *
 * 安全:本组件不接收也不处理鉴权 token;manifest 中的 chunk.uri 是服务端签发的
 * 短时预签名 URL,由底层 chunkLoader 直接 fetch,不经过 React 状态或持久存储。
 * loadError 仅展示 error.message,不输出点云内容或令牌。
 */
export function SceneCanvas({ manifest }: SceneCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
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

    const { rootBoundingBox } = planOctree(manifest);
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

    loadPointCloudOctree(manifest)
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
      if (pointCloudRef.current) {
        potree.updatePointClouds([pointCloudRef.current], camera, renderer);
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
    <div ref={containerRef} data-testid="scene-canvas" style={{ width: "100%", height: "100%" }}>
      {loadError ? <div role="alert">点云加载失败:{loadError}</div> : null}
    </div>
  );
}
```

- [ ] **Step 6: typecheck 验证(无 Vitest 测试可跑,靠类型检查 + 后续 e2e 兜底)**

Run: `pnpm --filter studio-web run typecheck`
Expected: 0 errors。

- [ ] **Step 7: Commit**

```bash
git add apps/studio-web/src/scene-renderer/WaypointMarker.ts \
  apps/studio-web/src/scene-renderer/WaypointMarker.test.ts \
  apps/studio-web/src/scene-renderer/SceneCanvas.tsx
git commit -m "feat(studio-web): WAYPOINT marker 渲染与 SceneCanvas 点击拾取/选中桥接"
```

---

### Task 8: SessionTopBar/StatusBar 状态展示 + App.tsx 顶层拼装

**Files:**
- Modify: `apps/studio-web/src/session-shell/SessionTopBar.tsx`
- Modify: `apps/studio-web/src/session-shell/SessionTopBar.test.tsx`
- Modify: `apps/studio-web/src/scene-renderer/StatusBar.tsx`
- Modify: `apps/studio-web/src/scene-renderer/StatusBar.test.tsx`
- Create: `apps/studio-web/src/revision-store/statusText.ts`
- Create: `apps/studio-web/src/revision-store/statusText.test.ts`
- Modify: `apps/studio-web/src/App.tsx`
- Modify: `apps/studio-web/src/App.test.tsx`

**Interfaces:**
- Consumes: Task 3 的 `useRevisionStore`(`lockState`/`lockMessage`/`expiresAt`/`saveStatus`)、`selectEffectiveFeatures`;Task 5 的 `ToolBar`;Task 6 的 `FeatureInspectorPanel`。
- Produces: `describeLockStatus(lockState, expiresAt, nowMs): string`、`describeSaveStatus(saveStatus): string`(纯函数,`session-shell` 保持对 `revision-store` 内部类型无感知,只接收 App.tsx 算好的展示字符串)。`SessionTopBar`/`StatusBar` 的新增 props 是本任务的终点,后续任务不再修改这两个组件。

**注意:** `App.tsx` 挂载后现在会无条件调用 `revision-store.initialize()`(不等 manifest 加载完成),这会影响 `App.test.tsx` 里已有的、session 加载成功但 manifest 未就绪的用例——它的 `fetchMock` 此前对"非 manifest 请求"一律返回会话 JSON,现在还会命中 `/revision/lock`,把会话 JSON 错误地当成 `AcquireLockResponse` 解析,进而污染 `revision-store` 状态。Step 11 会先修正这个既有测试的 `fetchMock`,再新增两个测试覆盖"锁冲突时不显示编辑工具"。`SceneCanvas` 依赖真实 `WebGLRenderer`,jsdom 没有 WebGL 上下文,所以新增测试会 `vi.mock` 掉 `SceneCanvas`,只验证 `App.tsx` 的条件渲染逻辑,不验证 Three.js 渲染本身(那部分职责在 Task 9 的 e2e)。

- [ ] **Step 1: 写失败测试(RED)—— `statusText.test.ts`**

```typescript
import { describe, expect, it } from "vitest";
import { describeLockStatus, describeSaveStatus } from "./statusText.js";

describe("describeLockStatus", () => {
  it("shows an acquiring message for idle/acquiring", () => {
    expect(describeLockStatus("idle", null, 0)).toContain("获取编辑锁");
    expect(describeLockStatus("acquiring", null, 0)).toContain("获取编辑锁");
  });

  it("shows remaining seconds when held", () => {
    const nowMs = new Date("2026-08-15T00:00:00Z").getTime();
    const expiresAt = "2026-08-15T00:00:30Z";
    expect(describeLockStatus("held", expiresAt, nowMs)).toContain("30s");
  });

  it("clamps remaining seconds at zero when already expired", () => {
    const nowMs = new Date("2026-08-15T00:01:00Z").getTime();
    expect(describeLockStatus("held", "2026-08-15T00:00:30Z", nowMs)).toContain("0s");
  });

  it("shows a read-only message for conflict", () => {
    expect(describeLockStatus("conflict", null, 0)).toContain("只读");
  });

  it("shows an unsaved-changes message for lost", () => {
    expect(describeLockStatus("lost", null, 0)).toContain("未保存");
  });
});

describe("describeSaveStatus", () => {
  it("maps each status to a non-empty label except idle", () => {
    expect(describeSaveStatus("idle")).toBe("");
    expect(describeSaveStatus("saving")).toContain("保存中");
    expect(describeSaveStatus("saved")).toContain("已保存");
    expect(describeSaveStatus("retrying")).toContain("待重试");
    expect(describeSaveStatus("error")).toContain("失败");
  });
});
```

- [ ] **Step 2: 运行测试验证失败**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/statusText.test.ts`
Expected: FAIL(模块不存在)。

- [ ] **Step 3: 创建 `statusText.ts`**

```typescript
import type { LockState, SaveStatus } from "./revisionReducers.js";

/** 顶部会话栏的编辑锁状态文案;session-shell 不需要知道 LockState 的具体取值。 */
export function describeLockStatus(
  lockState: LockState,
  expiresAt: string | null,
  nowMs: number,
): string {
  switch (lockState) {
    case "idle":
    case "acquiring":
      return "正在获取编辑锁…";
    case "held": {
      if (!expiresAt) {
        return "编辑锁:持有中";
      }
      const remainingSec = Math.max(
        0,
        Math.round((new Date(expiresAt).getTime() - nowMs) / 1000),
      );
      return `编辑锁:持有中(剩余 ${remainingSec}s)`;
    }
    case "conflict":
      return "编辑锁被占用,当前为只读模式";
    case "lost":
      return "编辑锁已丢失,后续修改未保存";
    default:
      return "";
  }
}

export function describeSaveStatus(saveStatus: SaveStatus): string {
  switch (saveStatus) {
    case "idle":
      return "";
    case "saving":
      return "保存中…";
    case "saved":
      return "已保存";
    case "retrying":
      return "网络中断,待重试";
    case "error":
      return "保存失败,请检查表单";
    default:
      return "";
  }
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/revision-store/statusText.test.ts`
Expected: PASS(9 tests)。

- [ ] **Step 5: 修改 `SessionTopBar.tsx`,新增 `editLockLabel`/`saveStatusLabel` 可选 props**

用以下内容整体替换:

```tsx
import type { ChunkManifest, MapSession } from "@hdmap/contracts";

/**
 * manifest 接收 ChunkManifest 的子集而非完整 PointCloudAsset，因为 studio-api 目前尚无
 * GET /point-cloud-assets/{assetId} 端点；坐标系(srid)和原点(origin)只能从
 * manifest 中获取。待后续 API 补全后可扩展为传完整资产对象。
 *
 * editLockLabel/saveStatusLabel 是 App.tsx 用 revision-store/statusText.ts 算好的展示
 * 字符串——session-shell 模块边界不允许它直接依赖 revision-store 的内部状态类型。
 */
interface SessionTopBarProps {
  session: MapSession;
  manifest: Pick<ChunkManifest, "pointCloudAssetId" | "srid" | "origin"> | null;
  editLockLabel?: string;
  saveStatusLabel?: string;
}

/** 顶部会话栏:项目/会话/点云资产/坐标基准 + (M1-3a 起)编辑锁与保存状态。 */
export function SessionTopBar({
  session,
  manifest,
  editLockLabel,
  saveStatusLabel,
}: SessionTopBarProps) {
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
      {editLockLabel ? <span data-testid="edit-lock-status">{editLockLabel}</span> : null}
      {saveStatusLabel ? <span data-testid="save-status">{saveStatusLabel}</span> : null}
    </header>
  );
}
```

- [ ] **Step 6: 在 `SessionTopBar.test.tsx` 追加新用例(不改动既有 3 个用例)**

在文件末尾、最后一个 `it` 闭合括号之后追加:

```typescript
  it("renders edit lock and save status labels when provided", () => {
    render(
      <SessionTopBar
        session={session}
        manifest={null}
        editLockLabel="编辑锁:持有中(剩余 30s)"
        saveStatusLabel="已保存"
      />,
    );
    expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("剩余 30s");
    expect(screen.getByTestId("save-status")).toHaveTextContent("已保存");
  });

  it("omits the lock/save status spans when labels are not provided", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.queryByTestId("edit-lock-status")).not.toBeInTheDocument();
    expect(screen.queryByTestId("save-status")).not.toBeInTheDocument();
  });
```

- [ ] **Step 7: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/session-shell/SessionTopBar.test.tsx`
Expected: PASS(5 tests)。

- [ ] **Step 8: 修改 `StatusBar.tsx`,新增 `waypointCount` prop**

用以下内容整体替换:

```tsx
import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

interface StatusBarProps {
  waypointCount: number;
}

/**
 * 底部状态条:chunk 加载/失败统计 + (M1-3a 起)当前草稿下的 WAYPOINT 计数。
 * waypointCount 计数本身也是"WAYPOINT 创建 → 自动保存 → 刷新后仍在"这条链路
 * 最直接的可观察验证信号,e2e 用它断言持久化成功,不依赖对已保存对象的
 * 像素级重新拾取。真实多级 LOD 与帧率展示留待后续性能里程碑。
 */
export function StatusBar({ waypointCount }: StatusBarProps) {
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
      <span>任务点:{waypointCount}</span>
      {failed > 0 ? <span role="alert">部分区块加载失败:{failed}</span> : null}
    </footer>
  );
}
```

- [ ] **Step 9: 更新 `StatusBar.test.tsx`,每处 `render(<StatusBar />)` 都补上 `waypointCount={0}`**

把三处:
```typescript
    render(<StatusBar />);
```
分别改为:
```typescript
    render(<StatusBar waypointCount={0} />);
```

并追加一个新用例(文件末尾、最后一个 `it` 闭合括号之后):

```typescript
  it("shows the waypoint count", () => {
    render(<StatusBar waypointCount={3} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("任务点:3");
  });
```

- [ ] **Step 10: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/scene-renderer/StatusBar.test.tsx`
Expected: PASS(4 tests)。

- [ ] **Step 11: 修改 `App.tsx`,整体替换为以下内容**

```tsx
import { useEffect, useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { SessionShell } from "./session-shell/SessionShell.js";
import { SessionTopBar } from "./session-shell/SessionTopBar.js";
import { useManifest } from "./session-shell/useManifest.js";
import { parseSessionUrl } from "./session-shell/parseSessionUrl.js";
import { ApiClientError, describeApiError } from "./api-client/errors.js";
import { SceneCanvas } from "./scene-renderer/SceneCanvas.js";
import { StatusBar } from "./scene-renderer/StatusBar.js";
import { ToolBar } from "./editor-tools/ToolBar.js";
import { FeatureInspectorPanel } from "./feature-inspector/FeatureInspectorPanel.js";
import { selectEffectiveFeatures, useRevisionStore } from "./revision-store/useRevisionStore.js";
import { describeLockStatus, describeSaveStatus } from "./revision-store/statusText.js";

interface SessionContentProps {
  session: MapSession;
  sessionId: string;
  token: string;
}

function SessionContent({ session, sessionId, token }: SessionContentProps) {
  const { data: manifest, error, isLoading, failureReason } = useManifest(sessionId, token);

  const isProcessing =
    failureReason instanceof ApiClientError && failureReason.code === "MANIFEST_NOT_READY";

  const initialize = useRevisionStore((state) => state.initialize);
  const teardown = useRevisionStore((state) => state.teardown);
  const lockState = useRevisionStore((state) => state.lockState);
  const expiresAt = useRevisionStore((state) => state.expiresAt);
  const saveStatus = useRevisionStore((state) => state.saveStatus);
  const waypointCount = useRevisionStore(
    (state) => selectEffectiveFeatures(state).filter((f) => f.featureType === "WAYPOINT").length,
  );

  useEffect(() => {
    void initialize(sessionId, token);
    return () => teardown();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sessionId, token]);

  const canEdit = lockState === "held";

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100vh" }}>
      <SessionTopBar
        session={session}
        manifest={manifest ?? null}
        editLockLabel={describeLockStatus(lockState, expiresAt, Date.now())}
        saveStatusLabel={describeSaveStatus(saveStatus)}
      />
      <div style={{ flex: 1, position: "relative" }}>
        {isLoading || isProcessing ? (
          <div role="status">点云正在处理中…</div>
        ) : error ? (
          <div role="alert" data-testid="manifest-error">
            {error instanceof ApiClientError ? describeApiError(error) : "发生未知错误"}
          </div>
        ) : manifest ? (
          <>
            {canEdit ? <ToolBar /> : null}
            <SceneCanvas manifest={manifest} />
            {canEdit ? <FeatureInspectorPanel /> : null}
            <StatusBar waypointCount={waypointCount} />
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

- [ ] **Step 12: 修正 `App.test.tsx` 里既有的"manifest 未就绪"用例的 `fetchMock`,避免它被新的 `/revision/lock` 调用污染**

找到 `it("shows a processing state while the manifest is not ready", ...)` 内部的:
```typescript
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
```

改为(新增对 `/revision/lock` 的显式路由,让它以 `LOCK_CONFLICT` 干净失败,不把会话 JSON 错误地当 `AcquireLockResponse` 解析):
```typescript
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(
          JSON.stringify({ code: "MANIFEST_NOT_READY", message: "处理中", traceId: "t1" }),
          { status: 409 },
        );
      }
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({ code: "LOCK_CONFLICT", message: "占用", traceId: "t1" }),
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
```

- [ ] **Step 13: 在 `App.test.tsx` 顶部追加 `vi.mock` 与共享 fixture,并在 `describe("App", ...)` 的 `afterEach` 里重置 revision-store**

在文件顶部 `import App from "./App.js";` 之后追加:
```typescript
import { useRevisionStore } from "./revision-store/useRevisionStore.js";

// SceneCanvas 依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文——这里只关心
// App.tsx 根据 lockState 做的条件渲染(是否显示编辑工具),不关心 Three.js 渲染本身
// (那部分由 Task 9 的 Playwright e2e 覆盖,与 SceneCanvas.tsx 现有的不写组件测试的约定一致)。
vi.mock("./scene-renderer/SceneCanvas.js", () => ({
  SceneCanvas: () => <div data-testid="scene-canvas-stub" />,
}));

const minimalManifest = {
  pointCloudAssetId: "asset-1",
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  chunks: [],
  trajectory: [],
};

const sessionBody = {
  id: "s1",
  projectId: "p1",
  status: "ASSET_INGESTED",
  createdAt: "2026-08-10T00:00:00Z",
};
```

找到:
```typescript
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setUrl("/");
  });
```

改为:
```typescript
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setUrl("/");
    useRevisionStore.getState().teardown();
  });
```

- [ ] **Step 14: 追加两个新用例,覆盖"锁冲突时降级只读、不显示编辑工具"(规格里明确要求的组件测试)**

在文件末尾、`describe("App", ...)` 块内最后一个 `it` 闭合括号之后追加:

```typescript
  it("renders editor tools once the manifest loads and the edit lock is held", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(JSON.stringify(minimalManifest), { status: 200 });
      }
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({
            revisionId: "rev-1",
            lockToken: "lock-1",
            expiresAt: "2026-08-15T00:00:45Z",
            version: 0,
          }),
          { status: 200 },
        );
      }
      if (url.includes("/features")) {
        return new Response(JSON.stringify([]), { status: 200 });
      }
      return new Response(JSON.stringify(sessionBody), { status: 200 });
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() => expect(screen.getByTestId("tool-bar")).toBeInTheDocument());
    expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("持有中");
  });

  it("hides editor tools and shows a read-only status when the edit lock is unavailable", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(JSON.stringify(minimalManifest), { status: 200 });
      }
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({ code: "LOCK_CONFLICT", message: "占用", traceId: "t1" }),
          { status: 409 },
        );
      }
      return new Response(JSON.stringify(sessionBody), { status: 200 });
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() =>
      expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("只读"),
    );
    expect(screen.queryByTestId("tool-bar")).not.toBeInTheDocument();
  });
```

- [ ] **Step 15: 运行测试验证通过**

Run: `pnpm --filter studio-web exec vitest run src/App.test.tsx`
Expected: PASS(5 tests:既有 3 个 + 新增 2 个)。

- [ ] **Step 16: 全量前端测试 + typecheck + lint 回归检查**

Run: `pnpm --filter studio-web run test && pnpm --filter studio-web run typecheck && pnpm --filter studio-web run lint`
Expected: 全部通过,无回归。

- [ ] **Step 17: Commit**

```bash
git add apps/studio-web/src/session-shell/SessionTopBar.tsx \
  apps/studio-web/src/session-shell/SessionTopBar.test.tsx \
  apps/studio-web/src/scene-renderer/StatusBar.tsx \
  apps/studio-web/src/scene-renderer/StatusBar.test.tsx \
  apps/studio-web/src/revision-store/statusText.ts \
  apps/studio-web/src/revision-store/statusText.test.ts \
  apps/studio-web/src/App.tsx \
  apps/studio-web/src/App.test.tsx
git commit -m "feat(studio-web): 顶层拼装编辑锁/保存状态展示与工具栏/检查器面板"
```

---

### Task 9: e2e —— WAYPOINT 创建持久化与只读角色阻断

**Files:**
- Modify: `apps/studio-web/e2e/registerFixture.ts`
- Create: `apps/studio-web/e2e/waypoint-editing.spec.ts`

**Interfaces:**
- Consumes: 已有的 `registerFixture()`(建项目/会话/资产/触发分块)。
- Produces: `RegisteredFixture` 新增 `reviewerToken` 字段——只有本任务的 e2e 用到,不影响 `session-viewer.spec.ts` 的既有用法(新增字段,不删除/不改名既有字段)。

- [ ] **Step 1: 修改 `registerFixture.ts`,新增 `reviewerToken`**

找到:
```typescript
export interface RegisteredFixture {
  sessionId: string;
  viewerToken: string;
  wrongRoleToken: string;
}
```

改为:
```typescript
export interface RegisteredFixture {
  sessionId: string;
  viewerToken: string;
  wrongRoleToken: string;
  reviewerToken: string;
}
```

找到:
```typescript
  const viewerToken = await issueToken("e2e-viewer", ["MAP_EDITOR"]);
  // ROBOT_GATEWAY 不在会话/manifest 读取端点允许的角色列表里,用于验证鉴权阻断。
  const wrongRoleToken = await issueToken("e2e-wrong-role", ["ROBOT_GATEWAY"]);

  return { sessionId: session.id, viewerToken, wrongRoleToken };
```

改为:
```typescript
  const viewerToken = await issueToken("e2e-viewer", ["MAP_EDITOR"]);
  // ROBOT_GATEWAY 不在会话/manifest 读取端点允许的角色列表里,用于验证鉴权阻断。
  const wrongRoleToken = await issueToken("e2e-wrong-role", ["ROBOT_GATEWAY"]);
  // MAP_REVIEWER 能读会话/manifest,但 revision/lock 与 feature-operations 都要求
  // MAP_EDITOR——用于验证 M1-3a 的"无编辑角色仍只读,不显示编辑工具"。
  const reviewerToken = await issueToken("e2e-reviewer", ["MAP_REVIEWER"]);

  return { sessionId: session.id, viewerToken, wrongRoleToken, reviewerToken };
```

- [ ] **Step 2: 创建 `waypoint-editing.spec.ts`**

```typescript
import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("waypoint editing", () => {
  test("MAP_EDITOR creates a WAYPOINT and autosave persists it across reload", async ({ page }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.getByRole("button", { name: "创建任务点" }).click();
    await page.getByTestId("scene-canvas").click({ position: { x: 400, y: 300 } });

    await expect(page.getByTestId("waypoint-form")).toBeVisible();
    await page.getByLabel("任务类型").selectOption("PATROL_POINT");
    await page.getByLabel("名称").fill("gate-1");
    await page.getByRole("button", { name: "确认创建" }).click();

    await expect(page.getByTestId("status-bar")).toContainText("任务点:1");
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    await page.reload();

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("任务点:1", { timeout: 10_000 });
  });

  test("blocks ground pick and shows an alert when the pick misses the point cloud", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("tool-bar")).toBeVisible();

    await page.getByRole("button", { name: "创建任务点" }).click();
    // 画布左上角远离点云,期望拾取未命中。
    await page.getByTestId("scene-canvas").click({ position: { x: 5, y: 5 } });

    await expect(page.getByRole("alert")).toContainText("无法确定落点");
    await expect(page.getByTestId("waypoint-form")).not.toBeVisible();
  });

  test("MAP_REVIEWER stays read-only: no editor tools, no inspector panel", async ({ page }) => {
    const { sessionId, reviewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${reviewerToken}`);

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).not.toBeAttached();
    await expect(page.getByTestId("waypoint-form")).not.toBeAttached();
    await expect(page.getByTestId("edit-lock-status")).toContainText("只读", { timeout: 10_000 });
  });
});
```

- [ ] **Step 3: 启动全栈并运行 e2e**

Run: `pnpm run demo:m0` (确保 docker compose 全栈健康;若已在运行可跳过) 然后 `pnpm --filter studio-web run e2e`
Expected: 6 tests PASS(既有 `session-viewer.spec.ts` 4 个 + `potree-spike.spec.ts` 1 个不受影响,新增 3 个通过)。

> 已知风险(执行时留意,不属于本步骤失败即回退实现的理由,而是要按实际现象排查):
> - 第一个用例在 `{x:400,y:300}` 点击是否总能命中点云,取决于 `e2e/fixtures/multi-chunk-cloud.pcd` 在默认取景(`computeResetView`)下的实际投影位置与 `PointCloudOctree.pick()` 的拾取窗口大小;如果稳定不命中,需要先用 Playwright trace 或临时截图确认实际点云投影范围,再调整点击坐标或相机操作,而不是放宽 `pickGround` 的判定阈值。
> - `edit-lock-status` 文案断言用的是 `describeLockStatus`/`describeSaveStatus`(Task 8)产出的确切子串("持有中"/"只读"/"已保存"),如果 Task 8 实现中调整了文案,这里要同步更新,保持两处一致。

- [ ] **Step 4: Commit**

```bash
git add apps/studio-web/e2e/registerFixture.ts apps/studio-web/e2e/waypoint-editing.spec.ts
git commit -m "test(studio-web): WAYPOINT 创建持久化与只读角色阻断 e2e"
```

---

## 完成后收尾(不属于任何单个 Task,全部 Task 完成后执行一次)

- [ ] 更新 `docs/implementation-status.md`:把 `M1-3/M1-4` 行拆成"M1-3a:编辑地基 + WAYPOINT 打通"已完成 + "M1-3b/M1-4:其余对象类型/关系工具/断网健壮性收尾"仍锁定,记录提交范围、测试结果(Vitest 用例数、Playwright 用例数)、交给子阶段 B 的固定接口(`pendingOperations` 队列/`pickGround` 返回形状/工具状态机,均已在设计规格"交给后续子阶段的契约"一节列出)。
- [ ] 跑一次 `pnpm run bootstrap`,确认 install/generate/typecheck/lint 四段全过,无跨包回归。
