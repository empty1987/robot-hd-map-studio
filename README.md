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

### M0-3:asset-worker(点云 manifest 写回,M0-6 起改用 PDAL+PotreeConverter 流式八叉树)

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
# 11 tests, 0 failures:
#   pcdToLas(3) + convertToOctree(3) + processAsset.integration(5,含真实 MinIO testcontainer)
```

`asset-worker` 通过 `POST /internal/process-asset` 被触发(端口 4000,已发布到宿主机,供 M0-5 端到端夹具脚本调用):校验点云 sha256 与轨迹结构 → PDAL 把 PCD 转成 LAS → 官方 PotreeConverter 2.0 转成流式八叉树(`metadata.json`+`octree.bin`+`hierarchy.bin`)→ 三个文件与 manifest 写入 MinIO → `PATCH /api/v1/gateway/assets/{assetId}/manifest` 回写 `studio-api`。studio-api 侧 `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 返回带短时预签名 URL(TTL 15 分钟)的 `PointCloudManifest`(3 个 potree URI + boundingBox + trajectory);manifest 未就绪时返回 `409 MANIFEST_NOT_READY`。已用真实 174 万点 LIO-SAM 点云验证全链路,详见 `docs/implementation-status.md` 的 M0-6 章节。

### M0-4:Web 前端只读 3D 点云/轨迹浏览器(`apps/studio-web`)

新增 React 19 + TypeScript + Vite 前端,通过 `@pnext/three-loader` 的 `loading2` 原生流式加载器 + Three.js 渲染 asset-worker 产出的流式八叉树与轨迹,按相机距离/屏幕误差动态加载/卸载节点(M0-6 起,取代早期手搭单层八叉树)。M0 阶段为只读浏览,不含编辑工具。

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
# 24 test files, 130 tests, 0 failures:
#   api-client(错误映射/describeApiError) + session-shell(URL 解析/会话门控) +
#   useManifest(退避轮询) + loadStreamingOctree(getUrl 文件名映射) +
#   编辑工具/属性检查器/revision-store(M1-3A) + 状态 store

# TypeScript 严格模式类型检查
pnpm --filter studio-web run typecheck

# ESLint
pnpm --filter studio-web run lint

# Playwright e2e(需后端整栈运行 + fixture 已注册)
pnpm --filter studio-web run e2e
# 4 tests: potree-spike(内存八叉树构建,无需后端) + session-viewer 3 个
#   (授权用户渲染点云与轨迹、错误角色被阻断、无 token 被阻断)
```

会话入口 URL 约定: `/session/{sessionId}?token={jwt}`。鉴权 token 仅通过 React props 传递,不写入浏览器持久存储。manifest 未就绪(409 `MANIFEST_NOT_READY`)时前端指数退避轮询,不接 WebSocket。点云渲染通过内存构建 Potree 八叉树(绕开 `Potree.loadPointCloud()` 文件加载路径)。

### M0-5:一键演示与文档收尾

新增 `scripts/` pnpm workspace 包(`@hdmap/scripts`),含确定性夹具生成器、compose 健康检查工具和端到端灌入编排脚本。根 `pnpm run demo:m0` 一键启动整条 M0 链路:

```bash
# 1. 准备环境变量(首次)
cp infra/compose/.env.example infra/compose/.env

# 2. 一键启动整栈 + 灌入夹具
pnpm run demo:m0
# 输出示例:
#   PROJECT_ID=<uuid>
#   SESSION_ID=<uuid>
#   ASSET_ID=<uuid>
#   VIEWER_URL=http://localhost:5173/session/<sessionId>?token=<token>

# 3. 在另一终端启动前端 dev server
pnpm --filter studio-web run dev

# 4. 用 VIEWER_URL 在浏览器中打开,查看只读 3D 点云与轨迹
```

`demo:m0` 做了什么:构建并启动 PostGIS + MinIO + studio-api + asset-worker + minio-init 五个容器 → 等待健康检查 → 建桶/上传夹具/创建项目会话/登记资产/触发 PDAL+PotreeConverter 转换处理。`minio-init` 是一次性服务,自动创建 MinIO bucket,保证整栈从零启动时不会因 bucket 不存在而失败。

夹具文件位于 `docs/fixtures/demo-park-a/`(程序化生成的去标识化合成数据,617 点 + 21 帧轨迹),是蓝图 9.1 `docs/fixtures/` 目录约定的"去标识化小型测试点云及地图基线"落地。

### M2-2:map-worker(INPUT/GEO 校验规则)+ studio-api 校验闭环

新增 `services/map-worker`(Python 3.11 / FastAPI / pydantic / shapely),无状态、无 DB,通过 `POST /internal/validate` 被 `studio-api` 同步调用,跑 INPUT-0xx(输入完整性)+ GEO-1xx(几何自洽)规则并返回 `MapWorkerResponse`(issues + summary)。`studio-api` 侧 `ValidationService.runToCompletion` 把 M2-1 停在 `RUNNING` 的 `ValidationRun` 推进为 `PASSED`/`BLOCKED`/`FAILED` 三终态。整栈(postgres + minio + studio-api + asset-worker + map-worker)可一键启动:

```bash
# 1. 准备环境变量(首次)
cp infra/compose/.env.example infra/compose/.env

# 2. 构建并启动整栈(含 map-worker 多阶段镜像构建)
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build

# 3. 验证健康检查
curl -sf http://localhost:8080/actuator/health   # studio-api → {"status":"UP"}
curl -sf http://localhost:4001/internal/validate  # map-worker 空体 → 422(pydantic 校验,符合预期)

# 4. 清理
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env down -v
```

本地开发 map-worker(不经 Docker):

```bash
# 创建 venv 并安装依赖(首次)
python -m venv services/map-worker/.venv
services/map-worker/.venv/Scripts/python -m pip install -e services/map-worker

# 启动(默认端口 4001)
services/map-worker/.venv/Scripts/uvicorn app.main:app --port 4001 --reload --app-dir services/map-worker
```

运行测试套件:

```bash
# studio-api(Java)
mvn -f services/studio-api/pom.xml test
# 128 tests, 0 failures:
#   AssetApiIntegrationTest(5) + CorsConfigTest(5) + SessionApiIntegrationTest(3) +
#   RevisionApiIntegrationTest(32) + FeatureApiIntegrationTest(13) +
#   ManifestServiceTest(2) + ManifestSuccessPathIntegrationTest(2) +
#   MapWorkerClientTest(4) + ValidationApiIntegrationTest(9) +
#   SnapshotSerializerTest(8) + FlywayMigrationTest + SecurityBaselineTest + ...
#   (M2-2 净增:MapWorkerClientTest 4 + ValidationApiIntegrationTest 重写为 9 + ManifestServiceTest 2)

# map-worker(Python,需先建 venv)
services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests
# 48 tests, 0 failures:
#   coordinates(4) + features(6) + geometry(15) + rules_input(4) + rules_geometry(11) + runner/end-to-end(8)
```

校验闭环数据流:`POST /api/v1/map-sessions/{sessionId}/revision/validate`(MAP_EDITOR)→ `ValidationService.startValidation`(TX1:冻结快照 + 创建 RUNNING `ValidationRun`)→ `runToCompletion`:`MapWorkerClient` 携 `X-Trace-Id` 同步调 `map-worker:4001/internal/validate`(请求体含快照 content + manifest 包围盒)→ worker 跑 INPUT/GEO 规则返回 issues/summary → `finalizeValidationRun`(TX2:有 BLOCKING → `BLOCKED`,无 → `PASSED`,落 issues);worker 调用失败/响应畸形 → `finalizeAsFailed`(`FAILED`,reason 进日志不进摘要)。三终态经 `GET /api/v1/validation-runs/{runId}` 与 `GET /api/v1/validation-runs/{runId}/issues` 查询。详见 `docs/implementation-status.md` 的 M2-2 章节。

map-worker 是 M2 质量闭环里第一个 Python 服务,无状态无 DB,所有持久化由 studio-api 完成;内部端点无鉴权,靠 compose 网络隔离。

### M3-A:审批签名密钥

M3-A 审批闭环(`services/studio-api`)要求一对 Ed25519 密钥:私钥在 `studio-api` 持有用于签名,公钥分发给 M3-B 的 `release-agent` 用于验签。**未配置时应用照常启动(仅 WARN 日志),但审批请求会返回 `SIGNING_KEY_UNAVAILABLE`。**

生成密钥对(完整脚本与说明见 [docs/runbooks/signing-key-generation.md](docs/runbooks/signing-key-generation.md)):

```bash
cd /tmp && cat > GenKey.java <<'EOF'
import java.security.*;
import java.util.Base64;
public class GenKey {
  public static void main(String[] a) throws Exception {
    KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    System.out.println("private=" + Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()));
    System.out.println("public=" + Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));
  }
}
EOF
java GenKey.java
```

配置环境变量(对应 Spring 配置项 `hdmap.signing.private-key` / `hdmap.signing.public-key` / `hdmap.signing.key-id`):

```bash
export HDMAP_SIGNING_PRIVATE_KEY=<PKCS#8 base64>
export HDMAP_SIGNING_PUBLIC_KEY=<X.509 base64>
export HDMAP_SIGNING_KEY_ID=<密钥标识,如 park-a-2026>
```

私钥只在 `studio-api` 持有;公钥分发给 M3-B 的 `release-agent` 用于验签。审批闭环数据流:`POST /api/v1/map-packages/{mapPackageId}/approval`(仅 `DEPLOYMENT_MANAGER`;批准与拒绝走同一端点,拒绝用请求体 `{"decision":"REJECTED","reason":"..."}`)→ `ApprovalService` 从 `map_package` 行读取哈希链构建 manifest → `ManifestSigner` Ed25519 签名 → `map_approval` 追加式落库(改判不删除旧行,置 `superseded=true` + 插新行)→ 会话状态推进 `APPROVED`。审批决策面板摘要:`GET /api/v1/map-packages/{mapPackageId}/approval-summary`(`DEPLOYMENT_MANAGER` 与 `SYSTEM_WORKER`)。详见 `docs/implementation-status.md` 的 M3-A 章节。

### M3-B:release-agent(发布与机器人交付)

M3-B 发布闭环采用双服务设计:`studio-api` 的 `GatewayModule`(deployment_job 工单状态机 + 回执幂等 + 超时兜底)与独立的 `release-agent` 服务(验签 + 哈希校验 + 原子安装 + 调网关 + 失败回滚 + 回传回执)。`release-agent` 与 `studio-api` 分进程/分容器运行(蓝图约束),已接入 Docker Compose。

**发布数据流**:`POST /api/v1/deployment-jobs`(`DEPLOYMENT_MANAGER`,四道门禁:包 READY + APPROVED 决议 + 会话 APPROVED + 唯一索引)→ `DeploymentService.createJob` 建单 + `ReleaseAgentClient.triggerDeploy` fire-and-forget 调 release-agent `POST /deploy` → release-agent 编排(Ed25519 验签 → MinIO 拉取 osm SHA256 校验 == manifest.lanelet2Sha256 → 原子安装 → 调网关 → 失败回滚)→ `ReceiptReporter` 回传 `POST /api/v1/gateway/deployment-receipts`(`ROBOT_GATEWAY`,幂等)→ 工单 DELIVERED/FAILED + 会话推进。超时兜底:`DeploymentScheduler` 周期扫描 DEPLOYING 超 60s 未回执的工单判 FAILED。

**端到端演示需配置配对的 Ed25519 密钥对**(studio-api 私钥签名、release-agent 公钥验签),否则审批签名不可用(返回 `SIGNING_KEY_UNAVAILABLE`)、release-agent 验签总失败。在 `infra/compose/.env` 设置(参考 `.env.example` 与 `docs/runbooks/signing-key-generation.md`):

```bash
HDMAP_SIGNING_PRIVATE_KEY=<base64 X.509 私钥>   # studio-api 签名
HDMAP_SIGNING_PUBLIC_KEY=<base64 X.509 公钥>     # studio-api + release-agent 验签
STUDIO_API_RECEIPT_TOKEN=<ROBOT_GATEWAY 角色 JWT> # release-agent 回传回执用,运维签发
HDMAP_GATEWAY_FAKE_RESULT=OK                      # FakeGateway 演示结果:OK/LOAD_FAILED/TIMEOUT
```

真实 ROS 1 / Autoware 加载协议未定义,当前用 `FakeGatewayAdapter` 占位(蓝图:未定义协议建适配器 + TODO,不猜测协议)。详见 `docs/implementation-status.md` 的 M3-B 章节。

```bash
# 整栈启动(含 release-agent,端口 8081)
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build

# 验证 release-agent 健康
curl -sf http://localhost:8081/actuator/health   # {"status":"UP"}

# release-agent 单独测试(13 测试)
mvn -f services/release-agent/pom.xml test
```

**排障:如果浏览器打开 `VIEWER_URL` 后一直显示"点云:加载中或尚未绑定"或网络错误**,常见原因是本机 `localhost` 的 IPv6(`::1`)解析路径被 VPN/安全客户端等软件影响,导致 Docker 转发的容器端口经 `localhost` 连不通(原生进程如 Vite dev server 不受影响,`127.0.0.1` 直连通常也不受影响)。排查方法:`curl http://127.0.0.1:8080/actuator/health` 能通但 `curl http://localhost:8080/actuator/health` 不通,即可确认是这个问题。规避方式:在 `infra/compose/.env` 中设置 `MINIO_PUBLIC_ENDPOINT=http://127.0.0.1:9000`(浏览器直连 MinIO 用),并在运行 `seed-demo-fixture`/`register-fixture`/`pnpm --filter studio-web run e2e` 时通过 `STUDIO_API_URL`/`ASSET_WORKER_URL`/`MINIO_ENDPOINT`/`VITE_STUDIO_API_URL` 环境变量临时覆盖为 `127.0.0.1`。**注意不要把 `MINIO_ENDPOINT` 当作 `demo:m0` 整条命令链的前缀覆盖**——它同时是 `docker-compose.yml` 里 studio-api 容器内部连接 MinIO 用的变量名(容器内必须是 `http://minio:9000`),整链路统一覆盖会连带污染容器内部配置;只在单独调用 `seed-demo-fixture`/e2e 时覆盖即可。
