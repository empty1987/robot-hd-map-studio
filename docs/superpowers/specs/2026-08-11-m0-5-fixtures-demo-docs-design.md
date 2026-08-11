# M0-5: 端到端夹具、一键演示与文档收尾 设计规格

> 本规格基于 `docs/superpowers/plans/2026-08-06-m0-fixtures-demo-docs.md`（原始计划）修正，适配 M0-2/M0-3/M0-4 实现后的当前代码库现实。

## 目标

创建 `scripts/` pnpm workspace 包，含确定性去标识化合成点云/轨迹夹具生成器、一键灌入编排脚本和 compose 健康检查工具。打通根 `pnpm run demo:m0` 一键启动整条 M0 链路。在 docker-compose.yml 中加 MinIO bucket 引导。M0-4 的 Playwright e2e 对全栈跑通作为 M0 退出条件验证。最后更新 `docs/implementation-status.md` 和 `README.md`。

## 架构

夹具数据生成是纯函数（可单测，确定性无随机数），生成结果作为固定文件提交进仓库 `docs/fixtures/demo-park-a/`（蓝图 9.1 指定位置）。端到端编排脚本（有副作用：调 MinIO/API）是普通 Node/TS 脚本，通过新增的 `scripts` pnpm workspace 包运行，不依赖任何测试框架。

M0-4 已有 `apps/studio-web/e2e/registerFixture.ts` 做 e2e 内联夹具注册。M0-5 的 `scripts/seedDemoFixture.ts` 是独立的 CLI 灌入脚本，与 e2e 的 `registerFixture.ts` 共享同一批 API 契约但代码独立——前者面向 `demo:m0` 一键演示，后者面向 Playwright 自动化测试。两者使用各自的夹具文件（`docs/fixtures/demo-park-a/` vs `apps/studio-web/e2e/fixtures/`）。

## 技术栈

- Node 20、TypeScript 严格模式（`tsx` 直接运行）
- `@aws-sdk/client-s3`（MinIO S3 兼容 API）
- Vitest（仅用于夹具生成器的单元测试）
- Docker Compose（后端栈编排）

## 全局约束

1. 夹具点云是程序化生成的合成数据，不使用任何真实园区采集数据，天然满足"去标识化"要求。
2. 生成器必须是确定性的（无随机数），保证同一份代码每次生成的文件字节完全一致，便于 `git diff` 审查与测试断言精确点数。
3. 一键启动脚本必须幂等：重复运行 `pnpm run demo:m0` 不应因资产已存在而报错（依赖 M0-2 `POST /api/v1/gateway/assets` 的幂等登记语义——同 sha256 + 同坐标基准 → 返回同一 asset id）。
4. 本计划是 M0 里程碑的最后一块拼图，完成后必须能一次性验证蓝图 10.1 M0 退出条件："点云哈希、坐标基准、轨迹叠加一致；浏览器只读访问受控"。
5. `studio-web` 不纳入 docker-compose（M0-4 决策：Playwright `webServer` 配置自动启动 dev server）。`demo:m0` 只编排后端栈 + 灌入夹具；前端 dev server 由用户在另一终端启动。
6. 鉴权 token 不写入浏览器持久存储（M0-4 冻结约束，继续生效）。

## 与现有 M0-5 计划的差异

原计划 `2026-08-06-m0-fixtures-demo-docs.md` 在 M0-2/M0-3/M0-4 实现前编写，以下假设已过时，本规格修正：

| 方面 | 原计划假设 | 修正后 |
|---|---|---|
| e2e 驱动 | `E2E_FIXTURE_SESSION_ID` 环境变量 → 解除 `test.skip` | M0-4 已用 `registerFixture()` 内联注册，无 skip 机制；e2e 直接对全栈跑 |
| e2e 命令 | `pnpm --filter @hdmap/studio-web run test:e2e` | `pnpm --filter studio-web run e2e` |
| studio-web 容器 | 在 compose 中，`waitForComposeHealth` 含 `studio-web` | 不在 compose；`waitForComposeHealth` 只等 4 个后端服务 |
| 登录页 | `/login` 页面 | `/session/{sessionId}?token={jwt}` 直接入口 |
| implementation-status.md | 从零创建 | 已存在含 M0-1 至 M0-4，追加 M0-5 章节 |
| README | 替换"启动方式"章节 | 追加 M0-5 一键演示小节 |
| MinIO bucket | 仅 seed 脚本内 `ensureBucket()` | compose 加 `minio-init` 一次性服务 + seed 脚本双保险 |

## 文件结构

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
infra/compose/docker-compose.yml         # 新增 minio-init 服务
package.json                             # 新增 demo:m0 脚本
README.md                                # 追加一键演示说明
```

## 任务分解

### Task 1: 确定性夹具生成器

创建 `scripts/` pnpm workspace 包。实现 `generateDemoPointCloud()`：生成 617 点的 ASCII PCD（81×7 地面带 + 25+25 两面墙点簇，无随机数）+ 21 帧轨迹（0..40 步进 2）。Vitest 3 个用例验证点数、确定性、轨迹形状。

**接口产出**：`generateDemoPointCloud(): { pcdText: string; trajectory: TrajectoryKeyframe[] }`

### Task 2: 生成并提交固定夹具文件

`writeDemoFixture.ts` 调用 Task 1 生成器，写入 `docs/fixtures/demo-park-a/point-cloud.pcd` 和 `trajectory.json`。运行后提交固定文件到仓库。交叉验证：asset-worker 的 `parseAsciiPcd` 能正确解析生成的 PCD（点数一致）。

### Task 3: Compose 健康检查等待脚本

`waitForComposeHealth.ts`：轮询 `docker compose ps --format json`，等待指定服务全部 `healthy`。支持命令行参数指定服务名列表，默认等 `postgres`/`minio`/`studio-api`/`asset-worker`。超时 120 秒。

**接口产出**：`waitForComposeHealth(serviceNames: string[], timeoutMs: number): Promise<void>`

### Task 4: 端到端夹具灌入编排脚本

`seedDemoFixture.ts`：建桶（`ensureBucket` 幂等）→ 上传 PCD/轨迹到 MinIO → 签发 SYSTEM_WORKER token → 建项目/会话 → 登记资产（幂等）→ 触发 asset-worker `/internal/process-asset` → 输出 `PROJECT_ID`/`SESSION_ID`/`ASSET_ID` + 浏览器入口 URL。从环境变量读取服务地址（`STUDIO_API_URL`/`ASSET_WORKER_URL`/`MINIO_ENDPOINT` 等），有合理默认值。

### Task 5: MinIO bucket 引导

在 `infra/compose/docker-compose.yml` 新增 `minio-init` 一次性服务：基于 `minio/mc` 镜像，`depends_on: minio: service_healthy`，执行 `mc alias set local ... && mc mb local/${MINIO_BUCKET}` 创建 bucket。`restart: "no"`，失败不重试。整栈从零启动时 bucket 自动创建，无需等 seed 脚本。

### Task 6: 根 `demo:m0` 一键脚本 + M0-4 e2e 全栈验证

根 `package.json` 新增 `demo:m0` 脚本：`docker compose up -d --build` → `waitForComposeHealth` → `seedDemoFixture`。输出 `SESSION_ID=<uuid>` 和会话 URL。

M0-4 e2e 全栈验证：启动全栈 → `pnpm --filter studio-web run e2e` → 4 个用例全部 PASS（`potree-spike` 不需后端 + `session-viewer` 3 个需全栈）。`--update-snapshots` 生成截图基线。验证 M0 退出条件：哈希链一致（seed 脚本 sha256 校验）、坐标基准一致（manifest srid=4547）、轨迹叠加一致（trajectoryCount=21）、权限边界（无 token/错误角色被阻断）。

### Task 7: 文档收尾

`docs/implementation-status.md`：里程碑总览 M0-5 状态从"⏳ 待开始"改为"✅ 完成"；新增 M0-5 章节（产出物、测试结果、Deferred 项、交接契约）；新增 M0 退出条件核对清单。

`README.md`：新增"一键演示"小节（`pnpm run demo:m0` + 浏览器入口 URL 约定）。

## 不在范围内（留到 M1）

以下 M0-3 deferred 项不在 M0-5 范围内：

- M0-3.x 清理 #1：asset-worker → studio-api 的 `X-Trace-Id` 透传
- M0-3.x 清理 #2：asset-worker Dockerfile 锁文件与 `.dockerignore`
- M0-3.x 清理 #3：ManifestController 改走 Service 层
- M0-3.x 清理 #4：各 Task 1-7 评审 Minor 项
- M0-5 deferred #6：asset-worker 权威校验（`GET /gateway/assets/{assetId}` 端点）
- M0-5 deferred #7：跨服务 seam test（manifest.json TS↔Java 序列化一致性）

## M0 完成后交给 M1 的契约

- `docs/implementation-status.md` 的 M0 表格是 M1 计划编写时必须先核对的现状基线。
- `pnpm run demo:m0` 打印的 `SESSION_ID=<uuid>` 格式（独占一行）是后续自动化脚本解析会话 ID 的稳定契约。
- `docs/fixtures/demo-park-a/` 是蓝图的"去标识化小型测试点云及地图基线"落地。
- M1 编辑功能需扩展 `packages/contracts/openapi/studio-api.yaml`（`MapRevision`/`SemanticFeature`/`FeatureRelation` schema）和 `infra/db` 迁移——遵循先扩展 contracts、再实现后端、再接前端的模式。
