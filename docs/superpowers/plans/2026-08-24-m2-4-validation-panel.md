# M2-4 前端 validation-panel 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 Web HD Map Studio 前端 validation-panel 模块,打通"提交校验→列出问题→点击定位→修复→复检"的完整反馈回路。

**Architecture:** 后端 `POST /validate` 同步返回终态(无需轮询)。前端用 TanStack Query 获取只读校验数据(与 useManifest 同构),用一个小 Zustand store(`useCameraCommandStore`)桥接 validation-panel 与 SceneCanvas 两个兄弟组件——点击问题项写入 focusTarget,SceneCanvas 订阅后瞬切相机到 anchor + 高亮 featureId 对应对象。

**Tech Stack:** React 19、TypeScript(严格)、TanStack Query 5、Zustand 5、three.js、Vitest、Playwright。

**Spec:** `docs/superpowers/specs/2026-08-24-m2-4-validation-panel-design.md`(设计规格,上游 `docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md` 第 324-360 行)。

## Global Constraints

- **studio-web 无 CSS 文件**:全用内联 `style` 对象(见 App.tsx/StatusBar.tsx)。不创建 `.css` 文件。
- **api-client 层只放纯 fetch 函数**:接收 `ApiClient`,返回 contracts 类型,不保留 UI 状态(CLAUDE.md 模块边界)。
- **contracts 类型已就绪**:`ValidationRun`/`ValidationIssue`/`ValidationSummary`/`ValidationIssueAnchor` 已从 `@hdmap/contracts` 导出,不手写重复类型。
- **ApiClient 在组件层构造**:仿 `useManifest.ts` 在 hook 内 `new ApiClient({ token })`,不依赖 revision-store 的模块级 client(它未暴露)。
- **校验只读**:用 TanStack Query(`useQuery`/`useMutation`),不新建 Zustand validation store;`useCameraCommandStore` 是相机桥接的例外,仿 `toolStore.ts` 模式。
- **validate 端点要求先持锁**:`POST /map-sessions/{sessionId}/revision/validate`,后端在未持锁时拒绝。"提交校验/复检"按钮仅在 `lockState === "held"` 时启用。
- **SceneCanvas 依赖 WebGL**:jsdom 无 WebGL 上下文,SceneCanvas 不写单元测试,由 Playwright e2e 覆盖(与现有注释约定一致,见 SceneCanvas.tsx 第 85-86 行)。
- **测试命令**:`npm test`(vitest run,在 apps/studio-web 目录)、`npx playwright test`(e2e)。
- **功能分支**:实现必须在 `feat/m2-4-validation-panel` 分支(从 master 切出),不得直接在 master 提交实现代码。
- **中文注释 + 中文 commit message**(项目 CLAUDE.md)。

---

## File Structure

| 文件 | 动作 | 职责 |
|---|---|---|
| `api-client/validationApi.ts` | 新建 | triggerValidation/getValidationRun/listValidationIssues 纯函数 |
| `api-client/validationApi.test.ts` | 新建 | 三个函数的 URL/返回值断言(仿 revisionApi.test.ts) |
| `scene-renderer/useCameraCommandStore.ts` | 新建 | Zustand store:focusTarget/focusOn/clear |
| `scene-renderer/useCameraCommandStore.test.ts` | 新建 | focusOn/clear 行为 |
| `scene-renderer/cameraControls.ts` | 修改 | 新增 computeAnchorFocusView |
| `scene-renderer/cameraControls.test.ts` | 修改 | 追加 computeAnchorFocusView 用例 |
| `scene-renderer/SceneCanvas.tsx` | 修改 | applyViewRef + 订阅 cameraCommandStore 的 useEffect |
| `validation-panel/useTriggerValidation.ts` | 新建 | useMutation 包装 triggerValidation |
| `validation-panel/useTriggerValidation.test.ts` | 新建 | mutation 调用 + 成功写 runId |
| `validation-panel/useValidationIssues.ts` | 新建 | useQuery 获取 issues,enabled by runId |
| `validation-panel/useValidationIssues.test.ts` | 新建 | enabled 语义 + queryKey |
| `validation-panel/IssueRow.tsx` | 新建 | 单条问题行,onClick focusOn |
| `validation-panel/ValidationPanel.tsx` | 新建 | 摘要徽章+问题列表+触发/复检按钮+折叠 |
| `validation-panel/ValidationPanel.test.tsx` | 新建 | 三终态渲染+列表+点击定位+按钮禁用 |
| `App.tsx` | 修改 | 挂载 ValidationPanel(传 sessionId/token) |
| `e2e/validation-flow.spec.ts` | 新建 | 退出门槛 e2e |

---

### Task 1: validationApi.ts —— 校验端点纯函数封装

**Files:**
- Create: `apps/studio-web/src/api-client/validationApi.ts`
- Test: `apps/studio-web/src/api-client/validationApi.test.ts`

**Interfaces:**
- Consumes: `ApiClient`(client.ts)、`ValidationRun`/`ValidationIssue`(@hdmap/contracts)
- Produces: `triggerValidation(client, sessionId)`/`getValidationRun(client, runId)`/`listValidationIssues(client, runId)`——Task 4/5 消费

- [ ] **Step 1: 写失败测试**

Create `apps/studio-web/src/api-client/validationApi.test.ts`:

```typescript
import { describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import { getValidationRun, listValidationIssues, triggerValidation } from "./validationApi.js";

// 仿 revisionApi.test.ts 的 fakeClient:只 stub 用到的方法
function fakeClient() {
  return {
    get: vi.fn(),
    post: vi.fn(),
    del: vi.fn(),
  } as unknown as ApiClient;
}

describe("validationApi", () => {
  it("triggerValidation posts to the session validate endpoint with empty body", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ id: "run-1", status: "PASSED" });

    const result = await triggerValidation(client, "session-1");

    expect(client.post).toHaveBeenCalledWith(
      "/map-sessions/session-1/revision/validate",
      {},
    );
    expect(result).toEqual({ id: "run-1", status: "PASSED" });
  });

  it("getValidationRun gets the validation-run detail endpoint", async () => {
    const client = fakeClient();
    (client.get as ReturnType<typeof vi.fn>).mockResolvedValue({ id: "run-1", status: "BLOCKED" });

    const result = await getValidationRun(client, "run-1");

    expect(client.get).toHaveBeenCalledWith("/validation-runs/run-1");
    expect(result).toEqual({ id: "run-1", status: "BLOCKED" });
  });

  it("listValidationIssues gets the validation-run issues endpoint", async () => {
    const client = fakeClient();
    const issues = [{ code: "TOPO-201", severity: "BLOCKING", anchor: { x: 1, y: 2, z: 0 } }];
    (client.get as ReturnType<typeof vi.fn>).mockResolvedValue(issues);

    const result = await listValidationIssues(client, "run-1");

    expect(client.get).toHaveBeenCalledWith("/validation-runs/run-1/issues");
    expect(result).toEqual(issues);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/api-client/validationApi.test.ts`
Expected: FAIL —— 模块不存在(导入解析失败)。

- [ ] **Step 3: 写最小实现**

Create `apps/studio-web/src/api-client/validationApi.ts`:

```typescript
import type { ValidationIssue, ValidationRun } from "@hdmap/contracts";
import type { ApiClient } from "./client.js";

/**
 * ValidationModule 端点的类型化封装(M2-1 已定义的端点),供 validation-panel 的
 * TanStack Query hooks 调用——hooks 不自己拼 URL 字符串,与 revisionApi 同一约定。
 *
 * 后端 POST /validate 同步返回终态(PASSED/BLOCKED/FAILED),无需轮询:前端一次
 * 调用即得结果,再 listValidationIssues 取问题列表。
 */

/** 提交校验(要求会话已持编辑锁)。返回终态 ValidationRun。 */
export function triggerValidation(
  client: ApiClient,
  sessionId: string,
): Promise<ValidationRun> {
  return client.post<ValidationRun>(
    `/map-sessions/${sessionId}/revision/validate`,
    {},
  );
}

/** 读取单个校验运行(状态/摘要)。 */
export function getValidationRun(
  client: ApiClient,
  runId: string,
): Promise<ValidationRun> {
  return client.get<ValidationRun>(`/validation-runs/${runId}`);
}

/** 读取某次校验的问题列表(含 code/severity/message/featureId/anchor)。 */
export function listValidationIssues(
  client: ApiClient,
  runId: string,
): Promise<ValidationIssue[]> {
  return client.get<ValidationIssue[]>(`/validation-runs/${runId}/issues`);
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/api-client/validationApi.test.ts`
Expected: PASS(3 个用例)。

- [ ] **Step 5: 提交**

```bash
git add apps/studio-web/src/api-client/validationApi.ts apps/studio-web/src/api-client/validationApi.test.ts
git commit -m "feat(studio-web): validationApi 校验端点纯函数封装(M2-4 Task 1)"
```

---

### Task 2: computeAnchorFocusView + useCameraCommandStore

**Files:**
- Create: `apps/studio-web/src/scene-renderer/useCameraCommandStore.ts`
- Create: `apps/studio-web/src/scene-renderer/useCameraCommandStore.test.ts`
- Modify: `apps/studio-web/src/scene-renderer/cameraControls.ts`
- Test: `apps/studio-web/src/scene-renderer/cameraControls.test.ts`

**Interfaces:**
- Consumes: `computeTrajectoryFocusView`(cameraControls.ts 既有)、Zustand `create`
- Produces: `computeAnchorFocusView(anchor)`(Task 3 SceneCanvas 消费)、`useCameraCommandStore`(Task 3/5 消费)

- [ ] **Step 1: 写 computeAnchorFocusView 失败测试**

Append to `apps/studio-web/src/scene-renderer/cameraControls.test.ts`(在文件末尾 `});` 前追加 describe):

```typescript
import { computeAnchorFocusView } from "./cameraControls.js";

describe("computeAnchorFocusView", () => {
  it("以锚点为目标,相机退到合理距离(不贴在目标点上)", () => {
    const view = computeAnchorFocusView({ x: 5, y: 6, z: 7 });

    // target 即锚点本身
    expect(view.target.toArray()).toEqual([5, 6, 7]);
  });

  it("使用默认 up(0,1,0),与复位/轨迹聚焦视角一致", () => {
    const view = computeAnchorFocusView({ x: 0, y: 0, z: 0 });

    expect(view.up.toArray()).toEqual([0, 1, 0]);
  });

  it("相机位置不在锚点上(有后退距离,非 NaN)", () => {
    const view = computeAnchorFocusView({ x: 1, y: 2, z: 3 });

    expect(Number.isNaN(view.position.x)).toBe(false);
    expect(Number.isNaN(view.position.y)).toBe(false);
    expect(Number.isNaN(view.position.z)).toBe(false);
    // 相机不应贴在目标点:position 与 target 有距离
    const dist = view.position.distanceTo(view.target);
    expect(dist).toBeGreaterThan(0);
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/scene-renderer/cameraControls.test.ts`
Expected: FAIL —— `computeAnchorFocusView` 未导出。

- [ ] **Step 3: 实现 computeAnchorFocusView**

Modify `apps/studio-web/src/scene-renderer/cameraControls.ts`,在 `computeTrajectoryFocusView` 之后追加:

```typescript
/**
 * 聚焦单个三维锚点(校验问题"点击定位"用):把锚点当作只有一个点的"轨迹",
 * 复用 computeTrajectoryFocusView 的 Box3 取景——单点时 Box3 退化为零体积点,
 * fitViewAlongDirection 内部 boundingRadius 下限 1 保证相机退到合理距离,
 * 不会贴到目标点上。
 *
 * 用结构类型 {x,y,z} 而非直接依赖 contracts 的 ValidationIssueAnchor,
 * 让 cameraControls 保持只依赖 three.js,不耦合契约层。
 */
export function computeAnchorFocusView(anchor: {
  x: number;
  y: number;
  z: number;
}): CameraView {
  const view = computeTrajectoryFocusView([[anchor.x, anchor.y, anchor.z]]);
  // 单点输入非空,computeTrajectoryFocusView 仅对空数组返回 null。
  // 防御性兜底:理论上不到达,保持返回类型非空。
  if (!view) {
    throw new Error("computeAnchorFocusView: 单点输入不应产生 null 视角");
  }
  return view;
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/scene-renderer/cameraControls.test.ts`
Expected: PASS(含新增 3 个用例)。

- [ ] **Step 5: 写 useCameraCommandStore 失败测试**

Create `apps/studio-web/src/scene-renderer/useCameraCommandStore.test.ts`:

```typescript
import { describe, expect, it } from "vitest";
import { useCameraCommandStore } from "./useCameraCommandStore.js";

describe("useCameraCommandStore", () => {
  it("初始 focusTarget 为 null", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    expect(useCameraCommandStore.getState().focusTarget).toBeNull();
  });

  it("focusOn 写入 anchor + featureId 到 focusTarget", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    useCameraCommandStore.getState().focusOn({ x: 5, y: 6, z: 7 }, "feature-1");

    const target = useCameraCommandStore.getState().focusTarget;
    expect(target).toEqual({
      anchor: { x: 5, y: 6, z: 7 },
      featureId: "feature-1",
    });
  });

  it("focusOn 接受 null featureId(跨对象问题只飞 anchor 不高亮)", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    useCameraCommandStore.getState().focusOn({ x: 1, y: 2, z: 3 }, null);

    expect(useCameraCommandStore.getState().focusTarget).toEqual({
      anchor: { x: 1, y: 2, z: 3 },
      featureId: null,
    });
  });

  it("clear 清空 focusTarget(消费命令)", () => {
    useCameraCommandStore.getState().focusOn({ x: 1, y: 2, z: 3 }, "f1");
    useCameraCommandStore.getState().clear();

    expect(useCameraCommandStore.getState().focusTarget).toBeNull();
  });
});
```

- [ ] **Step 6: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/scene-renderer/useCameraCommandStore.test.ts`
Expected: FAIL —— 模块不存在。

- [ ] **Step 7: 实现 useCameraCommandStore**

Create `apps/studio-web/src/scene-renderer/useCameraCommandStore.ts`:

```typescript
import { create } from "zustand";

/**
 * 相机聚焦命令——validation-panel(生产者)与 SceneCanvas(消费者)两个兄弟组件
 * 的桥接。validation-panel 点击问题项调 focusOn(anchor, featureId),SceneCanvas
 * 订阅 focusTarget 变化后瞬切相机 + 高亮对象,再 clear() 消费掉命令。
 *
 * 与 toolStore 同一模式(模块级 Zustand store),不经过 App 的 ref 穿透。
 * 这是相机联动的唯一通道,刻意只暴露"飞到某点+高亮某对象"一个原子命令,
 * 不暴露 controls/camera 实例(SceneCanvas 内部状态不外泄)。
 */
export interface CameraFocusTarget {
  anchor: { x: number; y: number; z: number };
  featureId: string | null;
}

interface CameraCommandState {
  focusTarget: CameraFocusTarget | null;
  /** 写入聚焦命令。featureId 为 null 时只移动相机不高亮对象(跨对象问题)。 */
  focusOn: (anchor: { x: number; y: number; z: number }, featureId: string | null) => void;
  /** 消费命令,清空 focusTarget。 */
  clear: () => void;
}

export const useCameraCommandStore = create<CameraCommandState>((set) => ({
  focusTarget: null,
  focusOn: (anchor, featureId) => set({ focusTarget: { anchor, featureId } }),
  clear: () => set({ focusTarget: null }),
}));
```

- [ ] **Step 8: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/scene-renderer/useCameraCommandStore.test.ts`
Expected: PASS(4 个用例)。

- [ ] **Step 9: 提交**

```bash
git add apps/studio-web/src/scene-renderer/cameraControls.ts apps/studio-web/src/scene-renderer/cameraControls.test.ts apps/studio-web/src/scene-renderer/useCameraCommandStore.ts apps/studio-web/src/scene-renderer/useCameraCommandStore.test.ts
git commit -m "feat(studio-web): computeAnchorFocusView + useCameraCommandStore 相机桥接(M2-4 Task 2)"
```

---

### Task 3: SceneCanvas 订阅 cameraCommandStore

**Files:**
- Modify: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`

**Interfaces:**
- Consumes: `useCameraCommandStore`(Task 2)、`useToolStore.selectFeature`(既有)、`computeAnchorFocusView`(Task 2)

**无单元测试**:SceneCanvas 依赖真实 WebGLRenderer,jsdom 无 WebGL 上下文(与现有注释约定一致,第 85-86 行)。由 Task 7 Playwright e2e 覆盖。

- [ ] **Step 1: 在主 useEffect 内用 ref 暴露 applyView**

SceneCanvas 的 `applyView` 是主 `useEffect`(第 104 行起)闭包内的函数,外部 useEffect 无法访问。在组件层新增 `applyViewRef`,在主 useEffect 内把 `applyView` 存进去。

Modify `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`:

1. 导入区(第 17 行 `computeTrajectoryFocusView` 附近)追加导入:
```typescript
import { computeAnchorFocusView } from "./cameraControls.js";
import { useCameraCommandStore } from "./useCameraCommandStore.js";
```
(注意:`computeTrajectoryFocusView` 已在第 17 行导入,`computeAnchorFocusView` 加到同一行或新行均可,保持导入风格一致。)

2. 在 `flatPointCloudRef`(第 102 行)之后追加 ref 声明:
```typescript
  /** 把主 useEffect 闭包内的 applyView 暴露给订阅 cameraCommandStore 的 useEffect。 */
  const applyViewRef = useRef<((view: View) => void) | null>(null);
```

3. 在主 useEffect 内 `applyView` 函数定义(第 245 行 `}` 闭合)之后追加:
```typescript
    applyViewRef.current = applyView;
```

4. 在主 useEffect 的 cleanup(返回函数)开头追加,卸载时清空 ref 避免旧闭包残留:
```typescript
    applyViewRef.current = null;
```
(找到主 useEffect 末尾的 `return () => {` 块,在第一行加。)

- [ ] **Step 2: 新增订阅 cameraCommandStore 的 useEffect**

在 SceneCanvas 组件体内,marker 重建 useEffect(第 580 行 `useEffect(() => {` 那个 `[features, selectedFeatureId]` 依赖的)之后,新增:

```typescript
  // 相机聚焦命令:validation-panel 点击问题项 → focusOn → 这里消费。
  // applyView 是主 useEffect 闭包内的函数,通过 applyViewRef 跨 effect 传递。
  // 瞬切(无飞行动画):直接设 camera.position/controls.target,OrbitControls
  // damping 提供轻微平滑(M2-4 设计决策 D3)。
  const focusTarget = useCameraCommandStore((state) => state.focusTarget);
  const clearFocusTarget = useCameraCommandStore((state) => state.clear);
  useEffect(() => {
    if (!focusTarget) {
      return;
    }
    const applyView = applyViewRef.current;
    if (!applyView) {
      return;
    }
    const view = computeAnchorFocusView(focusTarget.anchor);
    applyView(view);
    // featureId 非空时复用 toolStore 的高亮机制(选中对象 → marker 重建换色)
    if (focusTarget.featureId) {
      useToolStore.getState().selectFeature(focusTarget.featureId);
    }
    clearFocusTarget();
  }, [focusTarget, clearFocusTarget]);
```

- [ ] **Step 3: 类型检查**

Run: `cd apps/studio-web && npm run typecheck`
Expected: 通过(无 TS 错误)。`View` 类型已在该文件第 47 行定义,`applyViewRef` 签名匹配。

- [ ] **Step 4: 全量 vitest 确认无回归**

Run: `cd apps/studio-web && npm test`
Expected: 全部 PASS(SceneCanvas 本身无单测,但确保 Task 1/2 的测试与现有测试不冲突)。

- [ ] **Step 5: 提交**

```bash
git add apps/studio-web/src/scene-renderer/SceneCanvas.tsx
git commit -m "feat(studio-web): SceneCanvas 订阅 cameraCommandStore 实现点击定位(M2-4 Task 3)"
```

---

### Task 4: useTriggerValidation + useValidationIssues hooks

**Files:**
- Create: `apps/studio-web/src/validation-panel/useTriggerValidation.ts`
- Create: `apps/studio-web/src/validation-panel/useTriggerValidation.test.ts`
- Create: `apps/studio-web/src/validation-panel/useValidationIssues.ts`
- Create: `apps/studio-web/src/validation-panel/useValidationIssues.test.ts`

**Interfaces:**
- Consumes: `triggerValidation`/`listValidationIssues`(Task 1)、`ApiClient`、TanStack Query
- Produces: `useTriggerValidation(sessionId, token)`(Task 5 消费)、`useValidationIssues(runId, token)`(Task 5 消费)

- [ ] **Step 1: 写 useTriggerValidation 失败测试**

Create `apps/studio-web/src/validation-panel/useTriggerValidation.test.ts`:

```typescript
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook, waitFor } from "@testing-library/react";
import { type ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api-client/client.js";
import { useTriggerValidation } from "./useTriggerValidation.js";

// 仿 useManifest:hook 内部 new ApiClient({token})。这里 mock validationApi 的
// 顶层函数,使其返回固定 run,而非真实网络。
vi.mock("../api-client/validationApi.js", () => ({
  triggerValidation: vi.fn().mockResolvedValue({ id: "run-1", status: "PASSED" }),
}));

function wrapper({ children }: { children: ReactNode }) {
  const queryClient = new QueryClient();
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;
}

describe("useTriggerValidation", () => {
  it("mutate 调用 triggerValidation 并在 onSuccess 暴露返回的 runId", async () => {
    const { result } = renderHook(() => useTriggerValidation("session-1", "tok-1"), {
      wrapper,
    });

    let capturedRunId: string | undefined;
    act(() => {
      result.current.mutate(undefined, {
        onSuccess: (run) => {
          capturedRunId = run.id;
        },
      });
    });

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(capturedRunId).toBe("run-1");
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/validation-panel/useTriggerValidation.test.ts`
Expected: FAIL —— 模块不存在。

- [ ] **Step 3: 实现 useTriggerValidation**

Create `apps/studio-web/src/validation-panel/useTriggerValidation.ts`:

```typescript
import { useMutation } from "@tanstack/react-query";
import type { ValidationRun } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { triggerValidation } from "../api-client/validationApi.js";

/**
 * 提交校验/复检。后端 POST /validate 同步返回终态(无需轮询),所以用 useMutation
 * 一次性触发,成功后调用方拿 run.id 去 useValidationIssues 取问题列表。
 *
 * "复检"就是再次调 mutate——同一 hook,同一端点。
 */
export function useTriggerValidation(sessionId: string, token: string) {
  return useMutation<ValidationRun, Error, void>({
    mutationFn: async () => {
      // 仿 useManifest:在调用点 new ApiClient,token 不入持久存储。
      const client = new ApiClient({ token });
      return triggerValidation(client, sessionId);
    },
  });
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/validation-panel/useTriggerValidation.test.ts`
Expected: PASS。

- [ ] **Step 5: 写 useValidationIssues 失败测试**

Create `apps/studio-web/src/validation-panel/useValidationIssues.test.ts`:

```typescript
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { renderHook, waitFor } from "@testing-library/react";
import { type ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { useValidationIssues } from "./useValidationIssues.js";

const mockListValidationIssues = vi.fn();

vi.mock("../api-client/validationApi.js", () => ({
  listValidationIssues: (...args: unknown[]) => mockListValidationIssues(...args),
}));

function wrapper({ children }: { children: ReactNode }) {
  const queryClient = new QueryClient();
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;
}

describe("useValidationIssues", () => {
  it("runId 为 null 时不发起请求(enabled false)", () => {
    mockListValidationIssues.mockResolvedValue([]);
    renderHook(() => useValidationIssues(null, "tok-1"), { wrapper });

    expect(mockListValidationIssues).not.toHaveBeenCalled();
  });

  it("runId 非 null 时请求问题列表", async () => {
    const issues = [{ code: "TOPO-201", severity: "BLOCKING", anchor: { x: 1, y: 2, z: 0 } }];
    mockListValidationIssues.mockResolvedValue(issues);

    const { result } = renderHook(() => useValidationIssues("run-1", "tok-1"), { wrapper });

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(mockListValidationIssues).toHaveBeenCalledWith(expect.anything(), "run-1");
    expect(result.current.data).toEqual(issues);
  });
});
```

- [ ] **Step 6: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/validation-panel/useValidationIssues.test.ts`
Expected: FAIL —— 模块不存在。

- [ ] **Step 7: 实现 useValidationIssues**

Create `apps/studio-web/src/validation-panel/useValidationIssues.ts`:

```typescript
import { useQuery } from "@tanstack/react-query";
import type { ValidationIssue } from "@hdmap/contracts";
import { ApiClient, } from "../api-client/client.js";
import { listValidationIssues } from "../api-client/validationApi.js";

/**
 * 获取某次校验运行的问题列表。与 useManifest 同构(只读服务端数据)。
 * runId 为 null(尚未提交校验)时 enabled:false,不发请求。
 */
export function useValidationIssues(runId: string | null, token: string) {
  return useQuery<ValidationIssue[], Error>({
    queryKey: ["validation-issues", runId],
    queryFn: async () => {
      const client = new ApiClient({ token });
      return listValidationIssues(client, runId!);
    },
    enabled: runId !== null,
  });
}
```

- [ ] **Step 8: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/validation-panel/useValidationIssues.test.ts`
Expected: PASS。

- [ ] **Step 9: 提交**

```bash
git add apps/studio-web/src/validation-panel/useTriggerValidation.ts apps/studio-web/src/validation-panel/useTriggerValidation.test.ts apps/studio-web/src/validation-panel/useValidationIssues.ts apps/studio-web/src/validation-panel/useValidationIssues.test.ts
git commit -m "feat(studio-web): useTriggerValidation + useValidationIssues hooks(M2-4 Task 4)"
```

---

### Task 5: IssueRow + ValidationPanel

**Files:**
- Create: `apps/studio-web/src/validation-panel/IssueRow.tsx`
- Create: `apps/studio-web/src/validation-panel/ValidationPanel.tsx`
- Create: `apps/studio-web/src/validation-panel/ValidationPanel.test.tsx`

**Interfaces:**
- Consumes: `useTriggerValidation`/`useValidationIssues`(Task 4)、`useCameraCommandStore.focusOn`(Task 2)、`useRevisionStore.lockState`(既有)、contracts `ValidationIssue`/`ValidationRun`
- Produces: `<ValidationPanel sessionId token />`(Task 6 App.tsx 消费)

- [ ] **Step 1: 写 ValidationPanel 失败测试**

Create `apps/studio-web/src/validation-panel/ValidationPanel.test.tsx`:

```typescript
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
import { type ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ValidationPanel } from "./ValidationPanel.js";
import { useCameraCommandStore } from "../scene-renderer/useCameraCommandStore.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { initialRevisionState } from "../revision-store/revisionReducers.js";

// mock triggerValidation:默认返回 PASSED 空问题
const mockTriggerValidation = vi.fn();
vi.mock("../api-client/validationApi.js", () => ({
  triggerValidation: (...args: unknown[]) => mockTriggerValidation(...args),
  listValidationIssues: vi.fn().mockResolvedValue([]),
}));

function resetStores() {
  useCameraCommandStore.setState({ focusTarget: null });
  useRevisionStore.setState({ ...initialRevisionState, revisionId: "rev-1", lockState: "held" });
}

function renderWithProviders(ui: ReactNode) {
  const queryClient = new QueryClient();
  return render(<QueryClientProvider client={queryClient}>{ui}</QueryClientProvider>);
}

describe("ValidationPanel", () => {
  afterEach(() => {
    cleanup();
    resetStores();
    vi.clearAllMocks();
  });

  it("未提交校验时显示提交按钮,锁未持有时按钮禁用", () => {
    useRevisionStore.setState({ ...initialRevisionState, lockState: "unavailable" });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    const btn = screen.getByRole("button", { name: "提交校验" });
    expect(btn).toBeDisabled();
  });

  it("持锁时点击提交校验触发 triggerValidation,成功后显示 PASSED", async () => {
    resetStores();
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "PASSED",
      summary: { blockingCount: 0, warningCount: 0, byLayer: {} },
    });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    screen.getByRole("button", { name: "提交校验" }).click();

    // PASSED 徽章出现 + 复检按钮(复检=再次提交)
    expect(await screen.findByText("通过")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "复检" })).toBeInTheDocument();
  });

  it("BLOCKED 时列出问题,点击问题行触发相机聚焦", async () => {
    resetStores();
    const issue = {
      id: "i1",
      validationRunId: "run-1",
      code: "TOPO-201",
      severity: "BLOCKING",
      message: "通道端点孤立",
      featureId: "feature-1",
      anchor: { x: 5, y: 6, z: 0 },
    };
    // 先让 trigger 返回 BLOCKED run,再让 issues 返回该问题
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "BLOCKED",
      summary: { blockingCount: 1, warningCount: 0, byLayer: { TOPO: 1 } },
    });
    const { listValidationIssues } = await import("../api-client/validationApi.js");
    (listValidationIssues as unknown as ReturnType<typeof vi.fn>).mockResolvedValue([issue]);

    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);
    screen.getByRole("button", { name: "提交校验" }).click();

    const row = await screen.findByText("TOPO-201");
    row.click();

    const target = useCameraCommandStore.getState().focusTarget;
    expect(target).toEqual({
      anchor: { x: 5, y: 6, z: 0 },
      featureId: "feature-1",
    });
  });

  it("FAILED 时显示校验失败提示", async () => {
    resetStores();
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "FAILED",
      summary: { blockingCount: 0, warningCount: 0, byLayer: {} },
    });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    screen.getByRole("button", { name: "提交校验" }).click();

    expect(await screen.findByText("校验失败")).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd apps/studio-web && npm test -- src/validation-panel/ValidationPanel.test.tsx`
Expected: FAIL —— 模块不存在。

- [ ] **Step 3: 实现 IssueRow**

Create `apps/studio-web/src/validation-panel/IssueRow.tsx`:

```typescript
import type { ValidationIssue } from "@hdmap/contracts";
import { useCameraCommandStore } from "../scene-renderer/useCameraCommandStore.js";

interface IssueRowProps {
  issue: ValidationIssue;
}

/**
 * 单条校验问题行:严重度图标 + code + message,点击触发相机聚焦到锚点。
 * featureId 非空时同时高亮对象(由 SceneCanvas 消费命令时 selectFeature)。
 */
export function IssueRow({ issue }: IssueRowProps) {
  const focusOn = useCameraCommandStore((state) => state.focusOn);
  const isBlocking = issue.severity === "BLOCKING";

  return (
    <li
      data-testid="issue-row"
      style={{
        display: "flex",
        alignItems: "center",
        gap: "8px",
        padding: "6px 8px",
        cursor: "pointer",
        borderBottom: "1px solid #e0e0e0",
      }}
      onClick={() => focusOn(issue.anchor, issue.featureId ?? null)}
    >
      <span aria-label={isBlocking ? "阻塞" : "警告"} style={{ color: isBlocking ? "#d32f2f" : "#f9a825" }}>
        {isBlocking ? "⛔" : "⚠"}
      </span>
      <span style={{ fontWeight: 600, minWidth: "72px" }}>{issue.code}</span>
      <span>{issue.message}</span>
    </li>
  );
}
```

- [ ] **Step 4: 实现 ValidationPanel**

Create `apps/studio-web/src/validation-panel/ValidationPanel.tsx`:

```typescript
import { useState } from "react";
import { useTriggerValidation } from "./useTriggerValidation.js";
import { useValidationIssues } from "./useValidationIssues.js";
import { IssueRow } from "./IssueRow.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";

interface ValidationPanelProps {
  sessionId: string;
  token: string;
}

/** 状态徽章文案与颜色。 */
function statusBadge(status: string | undefined): { text: string; color: string } | null {
  if (status === "PASSED") return { text: "通过", color: "#2e7d32" };
  if (status === "BLOCKED") return { text: "阻断", color: "#d32f2f" };
  if (status === "FAILED") return { text: "校验失败", color: "#ef6c00" };
  return null;
}

/**
 * 右侧浮动校验面板:质量摘要(状态徽章 + 阻塞/警告计数)+ 问题列表 + 提交/复检按钮。
 * 校验是只读服务端数据,用 TanStack Query(与 useManifest 同构),不新建 Zustand
 * validation store。currentRunId 是组件本地 state。
 *
 * 模块边界(CLAUDE.md):只读不改判定——只展示问题、定位跳转、发起复检请求,
 * 不本地修改通过/失败结论。
 */
export function ValidationPanel({ sessionId, token }: ValidationPanelProps) {
  const [runId, setRunId] = useState<string | null>(null);
  const [collapsed, setCollapsed] = useState(false);
  const lockState = useRevisionStore((state) => state.lockState);
  const canEdit = lockState === "held";

  const trigger = useTriggerValidation(sessionId, token);
  const { data: run } = trigger;
  const issuesQuery = useValidationIssues(runId, token);

  const status = run?.status;
  const badge = statusBadge(status);
  const issues = issuesQuery.data ?? [];
  const blockingCount = run?.summary?.blockingCount ?? 0;
  const warningCount = run?.summary?.warningCount ?? 0;

  function handleSubmit() {
    trigger.mutate(undefined, {
      onSuccess: (result) => setRunId(result.id),
    });
  }

  const hasResult = run !== undefined;
  const submitLabel = hasResult ? "复检" : "提交校验";

  return (
    <div
      data-testid="validation-panel"
      style={{
        position: "absolute",
        top: "8px",
        right: "8px",
        width: "320px",
        maxHeight: "70vh",
        overflowY: "auto",
        background: "rgba(255,255,255,0.96)",
        border: "1px solid #ccc",
        borderRadius: "6px",
        boxShadow: "0 2px 8px rgba(0,0,0,0.15)",
        zIndex: 10,
      }}
    >
      <div
        style={{ display: "flex", justifyContent: "space-between", padding: "8px", cursor: "pointer" }}
        onClick={() => setCollapsed((c) => !c)}
      >
        <strong>校验</strong>
        <span>{collapsed ? "▸" : "▾"}</span>
      </div>
      {!collapsed && (
        <div style={{ padding: "0 8px 8px" }}>
          <div style={{ marginBottom: "8px" }}>
            <button onClick={handleSubmit} disabled={!canEdit || trigger.isPending}>
              {trigger.isPending ? "校验中…" : submitLabel}
            </button>
            {badge && (
              <span style={{ marginLeft: "8px", color: badge.color, fontWeight: 600 }}>
                {badge.text} · 阻塞 {blockingCount} / 警告 {warningCount}
              </span>
            )}
          </div>
          {status === "FAILED" && (
            <div role="alert" style={{ color: "#ef6c00" }}>
              校验失败,请重试
            </div>
          )}
          {issues.length > 0 && (
            <ul style={{ listStyle: "none", margin: 0, padding: 0 }}>
              {issues.map((issue) => (
                <IssueRow key={issue.id} issue={issue} />
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}
```

- [ ] **Step 5: 运行测试确认通过**

Run: `cd apps/studio-web && npm test -- src/validation-panel/ValidationPanel.test.tsx`
Expected: PASS(4 个用例)。

- [ ] **Step 6: 类型检查**

Run: `cd apps/studio-web && npm run typecheck`
Expected: 通过。

- [ ] **Step 7: 提交**

```bash
git add apps/studio-web/src/validation-panel/IssueRow.tsx apps/studio-web/src/validation-panel/ValidationPanel.tsx apps/studio-web/src/validation-panel/ValidationPanel.test.tsx
git commit -m "feat(studio-web): IssueRow + ValidationPanel 质量摘要与问题列表(M2-4 Task 5)"
```

---

### Task 6: App.tsx 挂载 ValidationPanel

**Files:**
- Modify: `apps/studio-web/src/App.tsx`

**Interfaces:**
- Consumes: `<ValidationPanel sessionId token />`(Task 5)

- [ ] **Step 1: 导入 ValidationPanel**

Modify `apps/studio-web/src/App.tsx`,在 `FeatureInspectorPanel` 导入(第 12 行)之后追加:

```typescript
import { ValidationPanel } from "./validation-panel/ValidationPanel.js";
```

- [ ] **Step 2: 在 relative 容器挂载**

在 SessionContent 的 `manifest ?` 分支内(第 83-89 行),`<SceneCanvas>` 与 `<FeatureInspectorPanel>` 之间(或 `<StatusBar>` 之前)追加:

```typescript
            <ValidationPanel sessionId={sessionId} token={token} />
```

最终该分支大致为:
```tsx
        ) : manifest ? (
          <>
            {canEdit ? <ToolBar /> : null}
            <SceneCanvas manifest={manifest} />
            <ValidationPanel sessionId={sessionId} token={token} />
            {canEdit ? <FeatureInspectorPanel /> : null}
            <StatusBar ... />
          </>
        ) : (
```

- [ ] **Step 3: 类型检查 + 全量 vitest**

Run: `cd apps/studio-web && npm run typecheck && npm test`
Expected: 通过(无回归)。App.test.tsx 若因新增面板挂载而需要更新,补充 `validation-panel` testid 可见性断言即可,不强制。

- [ ] **Step 4: 提交**

```bash
git add apps/studio-web/src/App.tsx
git commit -m "feat(studio-web): App 挂载 ValidationPanel(M2-4 Task 6)"
```

---

### Task 7: e2e 修复—复检闭环(退出门槛)

**Files:**
- Create: `apps/studio-web/e2e/validation-flow.spec.ts`
- Modify: `apps/studio-web/src/scene-renderer/SceneCanvas.tsx`(调试钩子,见下)

**Interfaces:**
- Consumes: `registerFixture`(e2e/ 既有)、M2-3 后端真实校验(TOPO-201)

**前提:** 后端 studio-api + map-worker + MinIO + asset-worker 全部运行(infra/compose)。

- [ ] **Step 1: SceneCanvas 暴露调试钩子供 e2e 断言相机定位**

e2e 无法直接读 React store;SceneCanvas 已有 `window.__zoomDebug` 先例(第 201 行)。在 Task 3 的 focusTarget useEffect 内,消费命令时把 anchor 写入 `window.__cameraFocusTarget`,供 e2e 断言相机确实飞到了锚点。

Modify `apps/studio-web/src/scene-renderer/SceneCanvas.tsx` 的 focusTarget useEffect(Task 3 新增),在 `applyView(view);` 之后追加:

```typescript
    // 调试钩子(仿 __zoomDebug):供 Playwright e2e 断言相机确实飞到锚点。
    (window as unknown as { __cameraFocusTarget?: unknown }).__cameraFocusTarget =
      focusTarget.anchor;
```

- [ ] **Step 2: 写 e2e**

Create `apps/studio-web/e2e/validation-flow.spec.ts`:

```typescript
import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("validation flow", () => {
  // 退出门槛(M2-4):注入通道断连 → 校验 BLOCKED → TOPO-201 在列表 → 点击 → 相机飞到锚点 → 修复 → 复检 PASSED
  test("MAP_EDITOR 提交校验看到 BLOCKED 问题,点击定位,修复后复检 PASSED", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    // 画两条端点不相邻的通道 → TOPO-201(通道端点孤立)。
    // 通道 A:(560,308)→(566,308)(已知命中点云簇的坐标,见 channel-editing.spec.ts)
    await page.getByRole("button", { name: "创建通道" }).click();
    const canvas = page.getByTestId("scene-canvas");
    await canvas.click({ position: { x: 560, y: 308 } });
    await canvas.click({ position: { x: 566, y: 308 } });
    await canvas.dblclick({ position: { x: 566, y: 308 } });
    await page.getByLabel("方向").selectOption("FORWARD");
    await page.getByRole("button", { name: "确认创建" }).click();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    // 通道 B:(560,420)→(566,420),端点距 A 约 112px,远超 0.5m 容差 → 孤立
    await page.getByRole("button", { name: "创建通道" }).click();
    await canvas.click({ position: { x: 560, y: 420 } });
    await canvas.click({ position: { x: 566, y: 420 } });
    await canvas.dblclick({ position: { x: 566, y: 420 } });
    await page.getByLabel("方向").selectOption("FORWARD");
    await page.getByRole("button", { name: "确认创建" }).click();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    // 提交校验
    await page.getByRole("button", { name: "提交校验" }).click();

    // 断言 BLOCKED + TOPO-201 在列表
    await expect(page.getByTestId("validation-panel")).toContainText("阻断", { timeout: 15_000 });
    await expect(page.getByTestId("validation-panel")).toContainText("TOPO-201");

    // 点击 TOPO-201 问题行 → 相机飞到锚点(调试钩子断言)
    await page.getByText("TOPO-201").click();
    await expect(async () => {
      const target = await page.evaluate(() => (window as unknown as { __cameraFocusTarget?: unknown }).__cameraFocusTarget);
      expect(target).toBeTruthy();
    }).toPass({ timeout: 5_000 });

    // 修复:删除通道 B(切 select 模式,点击通道 B 的 marker 选中,再删除)
    await page.getByRole("button", { name: "选择" }).click();
    await canvas.click({ position: { x: 560, y: 420 } });
    await expect(page.getByTestId("channel-form")).toBeVisible({ timeout: 5_000 });
    await page.getByRole("button", { name: "删除" }).click();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    // 复检
    await page.getByRole("button", { name: "复检" }).click();
    await expect(page.getByTestId("validation-panel")).toContainText("通过", { timeout: 15_000 });
  });
});
```

> **实现注意:** 通道 B 的 marker 拾取坐标(560,420)是否精确命中该通道的渲染对象,取决于相机取景与 marker 大小。若点击未命中(无 channel-form 弹出),用 `npx playwright test --debug` 或 `page.screenshot()` 校准坐标(与 channel-editing.spec.ts 第 20-23 行注释同一做法)。这不是规格缺陷,是真实点云夹具下的像素定位校准。

- [ ] **Step 3: 运行 e2e**

Run: `cd apps/studio-web && npx playwright test -- e2e/validation-flow.spec.ts`
Expected: PASS。

> 若环境未启动(studio-api/map-worker/MinIO/asset-worker),先 `docker compose up -d`(infra/compose)。e2e 依赖真实后端校验闭环,不能 mock。

- [ ] **Step 4: 提交**

```bash
git add apps/studio-web/e2e/validation-flow.spec.ts apps/studio-web/src/scene-renderer/SceneCanvas.tsx
git commit -m "test(studio-web): validation-flow e2e 修复—复检闭环(M2-4 Task 7 退出门槛)"
```

---

## 完成后

- 更新 `docs/implementation-status.md`:M2-4 行标记完成,M2 状态更新。
- 跑全量测试:`cd apps/studio-web && npm test && npx playwright test`。
- 全分支审查(subagent-driven-development 的 final review)。
