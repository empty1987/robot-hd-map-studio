# M2-4 前端 validation-panel 设计规格

> **上游规格:** `docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md` 第 324-330 行(前端 validation-panel 原则)、第 342-347 行(e2e 验收剧本)、第 358 行(M2-4 退出条件)。冲突以上游规格为准。

## 范围

实现 M2-4:前端 `validation-panel` 模块 + 问题三维定位,打通"提交校验 → 列出问题 → 点击定位 → 修复 → 复检"的完整反馈回路。

**退出条件(上游规格第 358 行):** 点击问题相机飞到锚点;修复—复检闭环的真实 e2e。

**不在范围内:** 持久 3D 问题标记渲染(在 anchor 处常驻警告图标)、Lanelet2 构建 UI(M2-6)、发布审批 UI(M3)。

## 关键事实基础(探索结论)

1. **后端校验是同步 HTTP:** `POST /api/v1/map-sessions/{sessionId}/revision/validate` 直接返回终态 PASSED/BLOCKED/FAILED(M2-1 已实现,集成测试已证明),**不需要轮询**。上游规格第 330 行"轮询 ValidationRun 状态"在此场景不成立——一次 POST 即得终态。
2. **contracts 类型已就绪:** `packages/contracts` 已导出 `ValidationRun`、`ValidationIssue`、`ValidationSummary`、`ValidationIssueAnchor`,形状已用 `validation.typecheck.ts` 锁定。
3. **api-client 基建已就绪:** `ApiClient` 封装 auth 头 + 统一错误转 `ApiClientError`;`revisionApi.ts` 是"纯函数接 ApiClient"的范式模板。
4. **状态管理:** Zustand(本地)+ TanStack Query(服务端缓存/轮询)。`useManifest.ts` 是 TanStack Query 退避轮询模板,`useRevisionStore.ts`/`toolStore.ts` 是 Zustand 模板。
5. **相机缺口:** `applyView(view)` 是 `SceneCanvas` 主 `useEffect` 内的闭包,外部组件无法调用。需新增桥接通道。
6. **对象高亮可复用:** `useToolStore.selectFeature(featureId)` + marker builder 的 `selected` 换色机制可直接复用。

## 设计决策

### D1: 数据层用 TanStack Query,不新建 Zustand validation store

校验是只读服务端数据(与 revision-store 的可写 ETag/锁不同),TanStack Query 天然适合。trigger 用 `useMutation`,issues 用 `useQuery`。`currentRunId` 是组件本地 `useState`。

### D2: 相机桥用 Zustand store(`useCameraCommandStore`)

仿 `toolStore`(已有 UI 状态 store 范式)。解耦 validation-panel 与 SceneCanvas 两个兄弟组件,比 `forwardRef` 穿透 App 干净。`focusOn` 把"移动相机 + 高亮对象"作为一个原子命令:

```typescript
// scene-renderer/useCameraCommandStore.ts
interface CameraCommandState {
  focusTarget: { anchor: { x: number; y: number; z: number }; featureId: string | null } | null
  focusOn: (anchor: ValidationIssueAnchor, featureId: string | null) => void
  clear: () => void
}
```

SceneCanvas 订阅 `focusTarget`,变化时执行 `applyView(computeAnchorFocusView(anchor))` + `selectFeature(featureId)`(featureId 非空才调),然后 `clear()` 消费掉命令。

### D3: 相机瞬切(无飞行动画)

复用现有 `applyView` 直接设 `camera.position`/`controls.target`,零新动画代码。OrbitControls 的 `enableDamping=true` 提供轻微平滑感。spec 用词"飞到"在此 MVP 接受为"视角跳到"。后续如需平滑飞行再引入 RAF 插值循环。

### D4: 不做持久 3D 问题标记渲染

退出条件 e2e 只要求"列表→点击→飞到→高亮→修复→复检",3D 警告图标非退出门槛(CLAUDE.md 模块边界对 scene-renderer 的总体职责描述,非 M2-4 强制)。YAGNI。SceneCanvas 因此不需要 issues 数据,只需相机命令——省掉一个 SceneCanvas↔面板的数据共享通道。

### D5: featureId 为 null 时只飞 anchor

INPUT-001/INPUT-002 等跨对象问题 `featureId` 为 null,只移动相机到 anchor,不调 `selectFeature`。

### D6: 右侧浮动面板

与 `FeatureInspectorPanel` 同层,`absolute` 定位贴右,可折叠。校验时展开列问题,平时收起不挡 3D 视图。质量摘要(状态徽章 + 阻塞/警告计数)放面板顶部。

### D7: 权限/前置

- panel 对 reviewer 可见(只读展示)。
- "提交校验/复检"按钮仅 `canEdit && 锁已持有`(revision-store)时启用——后端 validate 要求先持锁(M2-1 契约)。
- FAILED(系统故障)显示"校验失败,请重试"+ 重试按钮(再 POST)。

## 模块边界(CLAUDE.md)

| 模块 | 职责 | 禁止 |
|---|---|---|
| `validation-panel`(新) | 质量摘要、问题列表、触发/复检、定位跳转 | 不改校验结果;不直接调 WebGL API |
| `api-client`(扩展) | validationApi 纯 fetch 函数 | 不保留 UI 状态 |
| `scene-renderer`(扩展) | 订阅 cameraCommandStore,执行 applyView + selectFeature | 不发起 HTTP 写操作 |
| `editor-tools`(复用) | selectFeature 高亮机制 | 不直接改数据库模型 |

## 文件结构

| 文件 | 动作 | 职责 |
|---|---|---|
| `api-client/validationApi.ts` | 新建 | `triggerValidation`/`getValidationRun`/`listValidationIssues`,照 revisionApi 范式(纯函数接 ApiClient,返回 contracts 类型) |
| `validation-panel/useValidationIssues.ts` | 新建 | TanStack Query `useQuery`(key 含 runId,enabled by runId),与 useManifest 同构 |
| `validation-panel/useTriggerValidation.ts` | 新建 | `useMutation` 包装 triggerValidation,成功后写入 currentRunId |
| `validation-panel/ValidationPanel.tsx` | 新建 | 右侧浮动面板:摘要徽章 + 问题列表 + 触发/复检按钮。本地 state: currentRunId、collapsed |
| `validation-panel/IssueRow.tsx` | 新建 | 单条问题行,onClick → `focusOn(issue.anchor, issue.featureId)` |
| `validation-panel/ValidationPanel.css` | 新建 | 浮动面板样式(absolute 贴右,可折叠) |
| `scene-renderer/useCameraCommandStore.ts` | 新建 | Zustand store:`{focusTarget, focusOn, clear}` |
| `scene-renderer/cameraControls.ts` | 修改 | 新增 `computeAnchorFocusView(anchor: ValidationIssueAnchor): CameraView`;单点取景(Box3 退化时用 MIN_FRAMING_RADIUS 兜底,返回 3/4 视角) |
| `scene-renderer/SceneCanvas.tsx` | 修改 | 订阅 cameraCommandStore.focusTarget,变化时 applyView + selectFeature + clear |
| `App.tsx` | 修改 | 在 relative 容器挂载 `<ValidationPanel>` |

## 数据流

```
"提交校验"按钮
  → useTriggerValidation.mutate(sessionId)
  → triggerValidation(POST /validate)
  → 返回终态 ValidationRun(PASSED/BLOCKED/FAILED)
  → 写入 local currentRunId

useValidationIssues(currentRunId)
  → listValidationIssues(GET /issues/{runId})
  → 返回 ValidationIssue[]

点击 IssueRow
  → useCameraCommandStore.focusOn(issue.anchor, issue.featureId)
  → SceneCanvas 订阅到 focusTarget 变化
  → applyView(computeAnchorFocusView(anchor))   // 相机瞬切到 anchor
  → if featureId: useToolStore.selectFeature(featureId)  // 高亮对象
  → clear()  // 消费命令

用户修复草稿 → "复检"按钮 → 再次 triggerValidation → 拿新 runId → 新问题列表
```

## 质量摘要展示

| 终态 | 徽章 | 摘要 |
|---|---|---|
| PASSED | 绿色"通过" | 0 阻塞 / N 警告 |
| BLOCKED | 红色"阻断" | N 阻塞 / M 警告(列问题) |
| FAILED | 橙色"校验失败" | 系统故障,显示重试按钮 |

问题列表每行:severity 图标(阻塞/警告)+ code + message + featureId(可空)。BLOCKING 排前,WARNING 排后;同 severity 按 code 字母序。

## 测试策略(对应上游规格第 332-340 行)

### Vitest 组件(上游规格第 339 行)

- ValidationPanel 三终态渲染(PASSED 显示"通过",BLOCKED 列问题,FAILED 显示重试)。
- 问题列表渲染(数量、code、severity、排序)。
- 点击 issue → `useCameraCommandStore.focusTarget` 更新为 `{anchor, featureId}`(mock api-client 返回固定 issues)。
- featureId 为 null 的 issue 点击后 focusTarget.featureId 为 null,不触发 selectFeature。
- "提交校验"按钮在无锁/非 editor 时禁用。

### Vitest 单元

- `computeAnchorFocusView(anchor)` 单点取景返回合法 CameraView(position/target 在 anchor 附近,非 NaN)。

### Playwright e2e(退出门槛,上游规格第 344 行剧本 1)

注入通道断连 → 校验 BLOCKED → TOPO-201 出现在列表 → 点击 → 相机到断点(断言 `useCameraCommandStore.focusTarget` 或场景相机状态)→ 修复 → 复检 PASSED。复用 M1 已建 Playwright 基建。

## 交给后续里程碑的契约

- `useCameraCommandStore` 的"外部命令 → applyView"桥接模式可被 M2-5/M2-6 复用(如构建错误定位)。
- ValidationPanel 的 currentRunId 在 M2-6 构建 UI 中复用(构建要求 PASSED run)。
