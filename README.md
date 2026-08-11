# Web HD Map Studio

园区轮式保安机器人高清语义地图生产工作台。

> 完整产品与工程方案见 `Web_HD_Map_Studio_完整方案与Claude_Code实施蓝图.md` 及 `docs/`。当前仓库按 M0 → M1 → M2 → M3 里程碑顺序实现,详见 `CLAUDE.md`。

## 启动方式

### M0-1:workspace / contracts / compose 骨架

```bash
# 1. 安装依赖、生成 contracts 类型、类型检查、lint
pnpm run bootstrap

# 2. 启动基础设施(PostGIS + MinIO)
cp infra/compose/.env.example infra/compose/.env
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d

# 3. 构建并测试 studio-api(会自动生成 Java 端 contracts 模型)
mvn -q -f services/studio-api/pom.xml test
```

### M0-2:PostGIS 迁移 + Studio API(会话/点云资产登记)

studio-api 已接入 Docker Compose,可一键启动整栈(postgres + minio + studio-api):

```bash
# 1. 准备环境变量(首次)
cp infra/compose/.env.example infra/compose/.env

# 2. 构建并启动整栈(含 studio-api 多阶段镜像构建)
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build

# 3. 验证健康检查
curl -sf http://localhost:8080/actuator/health
# 期望: {"status":"UP"}

# 4. 清理
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env down -v
```

dev profile 下可通过 `POST /api/v1/dev/tokens` 签发测试 JWT 令牌(5 角色)。

### M0-3:asset-worker(点云分块 + manifest 写回)

新增 `asset-worker`(Node 20 / TypeScript / Fastify),与 `studio-api` 分进程,通过 HTTP 被显式触发(M0 阶段替代真实任务队列)。整栈(postgres + minio + studio-api + asset-worker)可一键启动:

```bash
# 1. 准备环境变量(首次)
cp infra/compose/.env.example infra/compose/.env

# 2. 构建并启动整栈
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build

# 3. 验证健康检查
curl -sf http://localhost:8080/actuator/health   # studio-api → {"status":"UP"}
curl -sf http://localhost:4000/health            # asset-worker → {"status":"UP"}

# 4. 清理
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env down -v
```

本地开发(不经 Docker)可分别启动两个服务:

```bash
# studio-api(需要本机 postgres + minio,见上方 compose)
mvn -f services/studio-api/pom.xml spring-boot:run

# asset-worker
pnpm --filter @hdmap/asset-worker run dev
```

运行测试套件:

```bash
mvn -f services/studio-api/pom.xml test
# 17 tests, 0 failures:
#   AssetApiIntegrationTest(5) + ManifestApiIntegrationTest(3) +
#   GeneratedContractsSmokeTest(2) + FlywayMigrationTest(1) +
#   SecurityBaselineTest(2) + SessionApiIntegrationTest(3) + StudioApiApplicationTests(1)

pnpm --filter @hdmap/asset-worker run test
# 9 tests, 0 failures:
#   chunking(3) + pcdParser(2) + processAsset.integration(4,含真实 MinIO testcontainer)
```

`asset-worker` 通过 `POST /internal/process-asset` 被触发(端口 4000,已发布到宿主机,供 M0-5 端到端夹具脚本调用):校验点云 sha256 与轨迹结构 → 网格分块(M0 单一 LOD)→ 分块与 manifest 写入 MinIO → `PATCH /api/v1/gateway/assets/{assetId}/manifest` 回写 `studio-api`。studio-api 侧 `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 返回带短时预签名 URL(TTL 15 分钟)的分块清单;manifest 未就绪时返回 `409 MANIFEST_NOT_READY`。

### M0-4:Web 前端只读 3D 点云/轨迹浏览器(`apps/studio-web`)

新增 React 19 + TypeScript + Vite 前端,通过 Potree 内存八叉树 + Three.js 渲染 M0-3 产出的分块点云与轨迹。M0 阶段为只读浏览,不含编辑工具。

```bash
# 1. 安装依赖(若首次)
pnpm install

# 2. 启动后端整栈(postgres + minio + studio-api + asset-worker)
cp infra/compose/.env.example infra/compose/.env
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build

# 3. 启动前端 dev server(Vite,默认 5173 端口)
pnpm --filter studio-web run dev

# 4. 浏览器访问会话入口
#    http://localhost:5173/session/{sessionId}?token={jwt}
#    token 由 dev profile 下 POST /api/v1/dev/tokens 签发
```

运行测试套件:

```bash
# Vitest 单元/集成测试
pnpm --filter studio-web run test
# 49 tests, 0 failures:
#   api-client(错误映射/describeApiError) + session-shell(URL 解析/会话门控) +
#   useManifest(退避轮询) + useChunkLoader(退避重试) +
#   PointCloudLoader(端到端编排) + 状态 store

# TypeScript 严格模式类型检查
pnpm --filter studio-web run typecheck

# ESLint
pnpm --filter studio-web run lint

# Playwright e2e(需后端整栈运行 + fixture 已注册)
pnpm --filter studio-web run e2e
# 3 tests: potree-spike + session-load-error + chunk-loading-progress
```

会话入口 URL 约定: `/session/{sessionId}?token={jwt}`。鉴权 token 仅通过 React props 传递,不写入浏览器持久存储。manifest 未就绪(409 `MANIFEST_NOT_READY`)时前端指数退避轮询,不接 WebSocket。点云渲染通过内存构建 Potree 八叉树(绕开 `Potree.loadPointCloud()` 文件加载路径)。

> 端到端夹具与全栈真实链路验证将随 M0-5 计划接入,详见 `docs/superpowers/plans/` 与 `docs/implementation-status.md`。
