# M0-4:Web 前端只读 3D 点云/轨迹浏览器 —— 设计

> 状态:已与用户确认,待转入 `superpowers:writing-plans` 生成实施计划。

## 1. 背景与范围

M0-3 已完成 `asset-worker`(点云分块、manifest 写回)与 `studio-api` 的 manifest 读取端点(带短时预签名 chunk URL)。M0-4 是 M0 里程碑的下一步:搭建 `apps/studio-web`,让地图工程师能在浏览器里**只读**打开一个已登记点云资产的会话,看到点云与轨迹在同一三维坐标系中正确叠加。

严格对齐 `CLAUDE.md` 的前端模块边界表,M0-4 只实现:

| 模块 | 职责 |
|---|---|
| `session-shell` | 会话加载、鉴权、路由 |
| `point-cloud-runtime` | manifest 拉取、chunk 调度、缓存、LOD、射线拾取 |
| `scene-renderer` | 点云、轨迹渲染(语义对象/问题标记留给 M1/M2) |
| `api-client` | REST 序列化、错误处理 |

**明确不做**(均为 M1 及以后):`editor-tools`、`feature-inspector`、`validation-panel`、`revision-store`;编辑锁、草稿保存、通道/区域/任务点/设施线绘制工具、属性表单、质量问题叠加、WebSocket 事件订阅、2D/俯视图独立模式(正交投影仅是同一 3D 场景的相机参数)。

真实园区去标识化演示数据与端到端夹具编排脚本是 M0-5 的工作;M0-4 只需要为自己的测试构造合成 fixture。

## 2. 已冻结的关键决策

### 2.1 点云渲染:Potree 加载引擎 + 适配层,而非整个 Potree 应用或纯自研渲染器

面向"百万平方米量级"园区建图的真实规模需求(原始点数可达千万至上亿级),浏览器端必须具备**八叉树分层 LOD + 视锥剔除 + 按需流式加载**能力。这正是 Potree 存在的核心价值,自行实现节点优先级调度、屏幕空间误差算法、GPU 缓冲区管理等价于重新发明 Potree,不符合"最少代码解决问题"原则,且是明确可预见会被推翻重写的技术债。

但 Potree 历史上是一个独立看板应用,不是可嵌入 Three.js 场景的库,与蓝图"点云渲染、语义对象渲染和拾取服务必须统一在同一坐标系统"的硬性要求冲突。因此采用:

- **Three.js** 作为场景/渲染基座(相机、场景图、轨迹折线、坐标轴、未来的语义对象都在这里)
- **Potree 的八叉树加载/流式引擎**(计划阶段需先做一次 GitHub/npm 检索确认当前维护状态最好的可嵌入包,例如 `@pnext/three-loader` 或同类继任项目,不在设计阶段锁定具体包名/版本)包装成 Three.js 场景里的一个点云对象,只借用其加载/流式/LOD 调度能力,不使用其独立 UI

### 2.2 后端格式适配:point-cloud-runtime 内的"伪八叉树"适配层

M0-3 的 `ChunkManifest` 是扁平的单 LOD chunk 列表(每个 chunk 一个裸 `Float32Array`,`lod: 0` 恒定),不是 Potree 期望的多级八叉树格式。`point-cloud-runtime` 内新增一个纯函数适配层,把 `ChunkManifest.chunks[]` 合成为"单层伪八叉树"视图:root 节点包围盒 = 所有 chunk 包围盒的并集,唯一一层子节点对应每个 chunk。

这样加载引擎的接口现在就能定下来,M1 的编辑工具(射线拾取、贴地落点)可以直接依赖 `point-cloud-runtime` 暴露的稳定接口。未来后端升级到真实多级八叉树(独立的性能里程碑,不在 M0-4 范围)时,只需替换适配层内部实现,不需要改动上层接口或已经建好的 M1 编辑工具。

### 2.3 状态管理:TanStack Query + Zustand

- **TanStack Query**:管理服务端数据(`MapSession`、`ChunkManifest`)的拉取、缓存、`409 MANIFEST_NOT_READY` 场景下的轮询重试
- **Zustand**:管理客户端状态(相机位姿、图层显隐、加载/渲染统计、鉴权 token)

### 2.4 会话引入:URL query param 携带 token

M0 阶段没有真实登录或 APP 会话跳转机制,只有 dev/test profile 下的 `/api/v1/dev/tokens` 自签发端点。Web 应用通过 `/session/{sessionId}?token=...` 打开会话,`token` 由外部脚本(测试/演示夹具)预先调用 `/api/v1/dev/tokens` 生成。这模拟了未来 APP 深链接跳转到 Studio 会话的真实形态,后续替换为真实登录/深链接时无需推翻这个入口约定。

`api-client` 只把 token 读入内存(Zustand store),**不写入 `localStorage`/`sessionStorage`**——虽然 `CLAUDE.md` 的"不得持久化"要求字面上针对的是编辑锁令牌(M0 尚无编辑锁),但同样的谨慎原则延伸适用于这里的会话令牌。

## 3. 数据流

```
浏览器打开 /session/{sessionId}?token=...
  │
  ├─ 1. session-shell 解析 URL → sessionId, token
  │
  ├─ 2. api-client: GET /map-sessions/{sessionId}  (Authorization: Bearer token)
  │      │
  │      ├─ 401/403 → 全屏阻塞态"无权限访问"，不渲染画布
  │      ├─ 404 → 全屏阻塞态"会话不存在"
  │      └─ 200 MapSession{pointCloudAssetId, status, ...}
  │
  ├─ 3. 若 pointCloudAssetId 非空:
  │      api-client: GET /map-sessions/{sessionId}/point-cloud/manifest
  │      │
  │      ├─ 409 MANIFEST_NOT_READY → 指数退避轮询，展示"点云处理中"（非错误态）
  │      └─ 200 ChunkManifest{srid, origin, chunks[], trajectory[]}
  │
  ├─ 4. point-cloud-runtime: chunks[] → 伪八叉树视图 → 喂给 Potree 加载引擎
  │      （逐 chunk 通过预签名 URL 拉取 Float32Array 二进制，失败按 chunk 级退避重试）
  │
  ├─ 5. scene-renderer（Three.js）:
  │      - 挂载点云对象（Potree 加载引擎管理的 LOD/流式节点）
  │      - 轨迹 → THREE.Line，坐标来自 trajectory[].position
  │      - 坐标轴、原点标记；顶部会话栏显示 srid / origin / 点云资产 ID
  │      - 相机控制：环绕/平移/缩放/复位(Home)/聚焦轨迹(R)/正交切换
  │
  └─ 6. 底部状态条订阅渲染器实时统计：当前 LOD、渲染点数、帧率、chunk 加载/失败状态
```

## 4. 错误处理

| 场景 | 处理方式 |
|---|---|
| 缺 token / token 无效 / 角色不匹配(401/403) | 全屏阻塞态,不渲染画布,不重试 |
| 会话/资产不存在(404) | 全屏阻塞态,提示会话不存在 |
| manifest 未就绪(409 `MANIFEST_NOT_READY`) | 非错误态,指数退避轮询,展示"点云处理中" |
| 单个 chunk 拉取失败(预签名 URL 过期、网络抖动) | chunk 级退避重试,不影响已加载的其他 chunk,不整体崩溃;状态条提示"部分区块加载失败" |
| 其他未预期错误 | 捕获并展示通用错误态 + `traceId`(便于对照服务端日志排查),不吞异常 |

不静默失败是贯穿全部场景的硬约束,与 `CLAUDE.md` 核心不变量一致。

## 5. 测试

- **单元测试**(Vitest):`ChunkManifest → 伪八叉树` 适配函数、`api-client` 的错误码→UI 状态映射、Zustand store 的状态转移
- **组件测试**(Vitest + Testing Library):鉴权失败态渲染、`MANIFEST_NOT_READY` 轮询态渲染、状态条在 mock 统计数据下的渲染
- **e2e 测试**(Playwright,本次新引入到仓库):
  - 新建一个跨多个网格 chunk 的合成点云 fixture(程序生成,几千点规模、覆盖至少 2×2 个网格 chunk)+ 一段轨迹,通过 M0-3 已有的 `asset-worker` fixture 触发流程注册为点云资产
  - 用正确 token 打开会话:断言点云与轨迹渲染出现、chunk 数与 manifest 一致
  - 用错误角色/无 token 打开会话:断言被阻断,不渲染画布
  - 截图基线(对应蓝图任务清单第 5 项"截图 + e2e 测试"要求)

## 6. 交付物与验收标准

- `apps/studio-web`(Vite + React + TypeScript 严格模式)可通过 `pnpm --filter studio-web run dev` 启动
- 能用合法 token 打开一个已绑定点云资产且 manifest 就绪的会话,看到点云与轨迹在同一坐标系下正确叠加
- 无 token / 错误角色 token 无法看到点云内容(全屏阻塞态)
- 单元 + 组件 + e2e 测试全部通过,e2e 覆盖多 chunk 场景与鉴权阻断场景
- `docs/implementation-status.md` 与 `README.md` 按惯例更新(交给实施计划的收尾任务)

## 7. 遗留到后续里程碑的项

- 真实多级八叉树 LOD(依赖 asset-worker 的性能里程碑,不在 M0-4 范围)
- 真实登录/APP 会话深链接机制(替换当前的 URL token 占位方案)
- 射线拾取的完整落地(M0-4 只需要 `point-cloud-runtime` 暴露拾取接口供 M1 编辑工具使用,M0-4 本身不需要一个可交互的拾取 UI,因为没有可选中的语义对象)
- WebSocket 事件订阅(`revision.saved` 等,M1+)
- 真实园区去标识化演示数据与端到端夹具编排脚本(M0-5)
