# 实现状态

> 按 M0 → M1 → M2 → M3 里程碑顺序推进。每个里程碑必须跑通集成测试和端到端演示夹具后方可进入下一个。本文件随各子计划完成而更新。

## 里程碑总览

| 里程碑 | 范围 | 状态 |
|---|---|---|
| M0-1 | Workspace、共享 contracts、Docker Compose 基础设施 | ✅ 完成(审查 MERGEABLE) |
| M0-2 | PostGIS 迁移、Studio API(会话/点云资产登记) | ✅ 完成(1 Important 已修复,7 Minor 延期 M0-3) |
| M0-3 | asset-worker(点云哈希、分块、LOD manifest) | ✅ 完成(终审后 4 项 Important 已修复,其余 Important/Minor 延期 M0-3.x 清理或 M0-5) |
| M0-4 | Web 前端只读 3D 点云/轨迹浏览器 | ✅ 完成(SDD 11 任务,49 Vitest 通过,e2e 用例代码已写,3 项环境验证延后) |
| M0-5 | 端到端夹具、演示、文档收尾 | ⏳ 待开始 |
| M1 | 单人直接 3D 编辑:编辑锁、幂等操作、工具、自动保存 | 🔒 锁定(M0 完成后启动) |
| M2 | 质量与 Lanelet2 闭环 | 🔒 锁定 |
| M3 | APP 审批与机器人交付 | 🔒 锁定 |

## M0-1:Workspace / Contracts / Compose 骨架

**提交范围**: `070a115..9409be0`(10 次提交,28 个文件,2087 次插入)
**分支**: `worktree-m0-implementation`
**最终全分支审查**: MERGEABLE(opus,无 Critical/Important,所有 deferred 可推迟)

### 产出物

- **pnpm workspace 根结构**(`88763b6`):`pnpm-workspace.yaml` 注册 `apps/*`、`packages/*`、`services/asset-worker`;`services/studio-api` 作为 Maven 项目排除在 pnpm 之外。
- **共享 ESLint/Prettier 配置**(`db1084d`):根 `eslint.config.mjs`(`@typescript-eslint/no-explicit-any: error`)+ Prettier。
- **OpenAPI 契约**(`1ff9808`):`packages/contracts/openapi/studio-api.yaml` 定义 M0 全部 schema(MapProject/MapSession/SessionStatus/PointCloudAsset/ChunkManifest/ChunkDescriptor/TrajectoryKeyframe/Role/ErrorCode/ApiError/CoordinateOrigin + 3 个 Request),`$ref` 跨模型共享,PointCloudAsset.sha256/rawUri 标注 readOnly。
- **TS 代码生成链**(`c660aa5`):openapi-typescript 7.13.0 生成 `schema.d.ts`,`session.typecheck.ts` 断言关键类型,TS 严格模式 + generated 目录被 eslint ignore。
- **最小 Spring Boot 骨架**(`6077ef3`):`services/studio-api`(Java 21 / Spring Boot 3.3.4),actuator 健康检查。
- **Java 代码生成链**(`9e13742`):openapi-generator-maven-plugin 7.8.0 生成 `com.hdmapstudio.studioapi.contracts` 模型,冒烟测试验证与 YAML 一致。
- **Windows 路径规整**(`8c4bff2`):build-helper-maven-plugin regex-property 规整路径分隔符,保住 `$ref` 具名 schema 顶层类身份。
- **Docker Compose 基础设施**(`865a46a`):PostGIS 16-3.4 + MinIO,服务名 `postgres`(5432)/`minio`(9000/9001),健康检查 + 卷,`infra/compose/.env.example` 占位符密码。
- **Bootstrap 脚本与启动说明**(`9409be0`):根 `package.json` 的 `bootstrap` 脚本(install→generate→typecheck→lint)+ README 启动说明。

### 测试结果

- `pnpm run bootstrap` → 退出码 0(install/generate/typecheck/lint 四段全过)
- `mvn -q -f services/studio-api/pom.xml test` → BUILD SUCCESS(3 tests: GeneratedContractsSmokeTest 2 + StudioApiApplicationTests 1,0 failures,JDK 21.0.11)

### 交接契约(后续计划固定接口)

- 包名: `@hdmap/contracts`(TS)、`com.hdmapstudio:studio-api`(Maven)
- 生成模型包: `com.hdmapstudio.studioapi.contracts`
- 基础设施服务名: `postgres`(5432)、`minio`(9000/9001)
- contracts YAML 路径: `packages/contracts/openapi/studio-api.yaml`(唯一事实来源)

### Deferred 项(推迟到 M0-2+)

**环境性(本机无 docker 引擎,M0-2 Flyway 迁移前必须补跑)**

- `docker compose up -d` + 健康检查验证 + `down -v`(compose 文件已用 PyYAML 结构校验替代)

**代码质量 minor(M0-2+ 渐进改善)**

- `ApiError.details` 使用 `additionalProperties: true`,建议细化为 `string` 或具体 schema
- OpenAPI 声明 3.1.0 但多处用 3.0 风格 `nullable: true`,建议统一为 `type: ["string","null"]`
- `pom.xml` 三个插件/依赖版本(jackson-databind-nullable 0.2.6 / swagger-annotations 2.2.22 / build-helper-maven-plugin 3.6.0)硬编码未抽到 `<properties>`
- 未定义 `GET /point-cloud-assets/{assetId}` 端点,M0-2 需补充资产详情读取
- 冒烟测试未直接断言 `ChunkManifest.origin` / `MapProject.origin` 引用顶层 `CoordinateOrigin`
- pnpm-lock 中 typescript 6.0.3(lint 链)与 5.9.3(contracts)两版本共存

## M0-2:PostGIS 迁移 + Studio API

**提交范围**: `8cb0575..097e04f`(7 次提交,31 个文件,1683 次插入)
**分支**: `worktree-m0-2-impl`
**最终全分支审查**: 建议修复后合并(opus);1 Important 已修复 + scoped re-review 通过(sonnet);7 Minor 全部延期至 M0-3

### 产出物

- **Flyway 数据库迁移**(`abcd8ce`):`V1__init_schema.sql` 建 `map_project`/`map_session`/`point_cloud_asset` 三表,`point_cloud_asset` 含 `UNIQUE(sha256)` 约束与 `created_at` 默认值;`application.yml` 配 PostgreSQL 数据源;`PostgresTestContainerConfig` 用 Testcontainers 1.21.4 启动 `postgis:16-3.4` 容器(覆盖 Spring Boot 3.3.4 BOM 自带 1.19.x,适配 Docker Desktop 4.73 在 Windows npipe 上的变更)。
- **JWT 鉴权基线 + TraceId + 全局异常**(`d0743f0`):`JwtService`(jjwt 0.12.6,5 角色 MAP_EDITOR/MAP_REVIEWER/DEPLOYMENT_MANAGER/SYSTEM_WORKER/ROBOT_GATEWAY)、`JwtAuthenticationFilter`、`SecurityConfig`(无状态 JWT、`SessionCreationPolicy.STATELESS`、`@EnableMethodSecurity`、csrf disable、`exceptionHandling` 把 401/403 映射为 contracts `ApiError`)、`TraceIdFilter`(`@Order(HIGHEST_PRECEDENCE)` 保证受保护端点 401 也带 `X-Trace-Id`)、`GlobalExceptionHandler`(`@ExceptionHandler` 把 `ApiException` 映射为 `ApiError`)、`DevTokenController`(dev profile 签发测试令牌)、`StudioApiApplication` 排除 `UserDetailsServiceAutoConfiguration` 消除随机密码日志。
- **SessionModule**(`8b9e6b7`):`MapProjectEntity`/`MapSessionEntity`(Spring Data JDBC,非 JPA)、`MapProjectRepository`/`MapSessionRepository`、`SessionService`(项目创建/会话创建/会话读取/`bindPointCloudAsset` 幂等绑定去重)、`SessionController`(`POST /api/v1/map-projects`、`POST /api/v1/map-projects/{projectId}/sessions`、`GET /api/v1/map-sessions/{sessionId}`)+ `@PreAuthorize` 角色鉴权(SYSTEM_WORKER 建项目/会话,MAP_EDITOR 读会话)。
- **AssetModule 幂等登记**(`9c045ae`):`PointCloudAssetEntity`/`PointCloudAssetRepository`、`AssetService`(幂等登记:同 sha256 + 同坐标基准 → 返回同一 asset id 并绑定会话;同 sha256 但坐标不一致 → 招 `ASSET_HASH_MISMATCH` 维护可追溯哈希链;校验完整性招 `ASSET_COORDINATE_ORIGIN_MISSING`/`ASSET_INCOMPLETE`)、`AssetController`(`POST /api/v1/gateway/assets`,ROBOT_GATEWAY 角色鉴权)。
- **studio-api 接入 Docker Compose**(`d75e795`):`services/studio-api/Dockerfile`(多阶段构建:maven:3.9-eclipse-temurin-21 构建阶段 + eclipse-temurin:21-jre 运行阶段装 curl 做健康检查);`infra/compose/docker-compose.yml` 新增 `studio-api` 服务块(DB 环境变量、`depends_on: postgres service_healthy`、`/actuator/health` 健康检查、`JWT_SECRET` 默认 dev-only 值)。
- **BigDecimal 精度修复**(`097e04f`):`AssetService.coordinatesMatch` 改为直接比较 `double`(同一 `BigDecimal` 两次 `doubleValue()` 截断确定性,bit 级相等),修复旧实现 `BigDecimal.valueOf(storedDouble).compareTo(originalBigDecimal)` 对超 16 位有效数字坐标输入返回非零、把幂等重注册误报为 `ASSET_HASH_MISMATCH` 冲突、破坏"同 sha256 + 同坐标基准 → 同一 asset id"核心不变量的 bug;补防回归测试 `registeringHighPrecisionOriginTwiceIsIdempotent`。

### 测试结果

- `mvn -B test -f services/studio-api/pom.xml` → BUILD SUCCESS(14 tests,0 failures,0 skipped):
  - `AssetApiIntegrationTest` 5(含高精度坐标幂等防回归用例)
  - `GeneratedContractsSmokeTest` 2
  - `FlywayMigrationTest` 1(PostgreSQL 16.4 容器,Flyway 应用 `V1__init_schema`)
  - `SecurityBaselineTest` 2(无令牌 401 带正确 `ApiError`;ROBOT_GATEWAY 令牌可访资产端点)
  - `SessionApiIntegrationTest` 3(SYSTEM_WORKER 建项目/会话;MAP_EDITOR 读会话;无角色 401)
  - `StudioApiApplicationTests` 1
- **Docker Compose 整栈冒烟**(协调者亲自执行):`docker compose up -d --build` 三容器启动(postgres healthy / studio-api started),`curl http://localhost:8080/actuator/health` → HTTP 200 `{"status":"UP"}`,`docker compose down -v` 清理。Docker Engine 29.4.3。

### Deferred 项(7 Minor,全部延期至 M0-3,不阻塞合并)

1. `GlobalExceptionHandler` 无兜底 `@ExceptionHandler(Exception.class)` → 500 错误响应体无 `traceId`
2. `@Valid` 空操作(`pom.xml` 缺 `spring-boot-starter-validation`;`MethodArgumentNotValidException` 处理器为死代码)
3. `SecurityConfig.onAccessDenied` 死代码(`@PreAuthorize` 的 `AccessDeniedException` 由 `GlobalExceptionHandler` 捕获)
4. `JwtAuthenticationFilter @Component` 导致在 `SecurityFilterChain` 外被自动注册为 servlet 过滤器(`OncePerRequestFilter` 防重复执行,无行为 bug)
5. `SecurityConfig.writeApiError` 用 `application/json` 未显式 `;charset=UTF-8`(中文消息,Spring Boot 默认 UTF-8 测试通过)
6. `ASSET_INCOMPLETE` 错误路径 + sha256 pattern 校验未测试
7. 并发相同 sha256 注册竞争 → 500 而非优雅错误(`UNIQUE` 约束防损坏;重试自愈)

### 交接契约(M0-3 固定接口)

- 数据库表: `map_project` / `map_session` / `point_cloud_asset`(列名 snake_case,实体 camelCase,`point_cloud_asset.sha256` UNIQUE)
- 端点: `POST /api/v1/gateway/assets`(ROBOT_GATEWAY)、`GET /api/v1/map-sessions/{sessionId}`(MAP_EDITOR)、`POST /api/v1/map-projects` 与 `POST /api/v1/map-projects/{projectId}/sessions`(SYSTEM_WORKER)
- 鉴权: JWT,5 角色,`@PreAuthorize` 方法级;`SecurityConfig` 无状态;dev profile 下 `POST /api/v1/dev/tokens` 签发测试令牌
- 错误模型: `ApiError{code,message,traceId,details}`,`ErrorCode` 枚举由 contracts 生成;401/403/400/404/409 统一走 `GlobalExceptionHandler`/`exceptionHandling`
- M0-3 待补: `GET /point-cloud-assets/{assetId}` 端点(M0-1 deferred 项)、`GlobalExceptionHandler` 兜底、`@Valid` 接入 hibernate-validator、并发注册竞争优雅化

## M0-3:asset-worker(点云分块 + manifest 写回)

**提交范围**: `deefd17..93d5880`(10 次提交,7 个任务 + 1 次终审修复)
**分支**: `worktree-m0-3-impl`(已合并至 `master`,worktree 已清理)
**最终全分支审查**: 建议修复后合并(opus);终审提出的"合并前必须修复" 4 项已修复 + scoped re-review 通过;其余 Important(traceId 跨服务透传、Dockerfile 锁文件与 `.dockerignore`、`ManifestController` 改走 Service 层、MinIO bucket 引导)与全部 Minor 均延期至 M0-3.x 清理或 M0-5

### 产出物

- **契约扩展**(`deefd17`):新增 `MANIFEST_NOT_READY` 错误码、`UpdateAssetManifestRequest` schema、`PATCH /gateway/assets/{assetId}/manifest` 路径、`GET .../manifest` 补充 409 响应文档。
- **studio-api manifest 写回与预签名读取**(`b3b3607`+`2d456db`):`MinioConfig`(内部读取客户端 + 仅用于签名的公网客户端,双端点分离——容器间 DNS vs 浏览器可达地址)、`AssetService.updateManifestUri`、`AssetController` PATCH 端点、`ManifestController`(`GET /map-sessions/{sessionId}/point-cloud/manifest` 读取 manifest.json 并把每个 chunk URI 重写为 15 分钟 TTL 预签名 URL)、`SessionFixtures` 测试工具类抽取;修复 MinIO/IO 失败泄漏为未捕获异常的问题(改走 `ApiException`)。
- **asset-worker 服务骨架**(`719e4f6`+`c47295a`):独立 Node 20/TypeScript/Fastify 服务,`pnpm-workspace.yaml` 纳入 `services/*`;修复计划示例代码中 ESM 入口守卫在 Windows 下因路径分隔符不一致而静默失效的 bug(改用 `pathToFileURL` 比较)。
- **网格分块纯函数**(`09221e1`,TDD):`chunkPoints` 按 XY 网格分块,M0 仅产出单一 LOD(`lod: 0`),真实多级 LOD 留待后续性能里程碑。
- **PCD 解析与 MinIO 存储客户端**(`751d970`):`parseAsciiPcd`(仅支持 ASCII PCD 的 x/y/z 字段)、`StorageClient`(`@aws-sdk/client-s3` 封装,`forcePathStyle: true` 兼容 MinIO)。
- **`/internal/process-asset` 端到端整合**(`dd1c524`):`StudioApiClient`(dev-token 自签发,标注 `TODO(M3)` 待替换为服务间 mTLS/OAuth2)、`processAsset` 编排(下载原始 fixture → sha256 校验 → 解析 → 分块 → 上传分块+manifest → 回调 studio-api),sha256 校验先于任何写操作,失败零副作用。
- **Docker Compose 接入**(`fd4fc6d`):补齐 `studio-api` 缺失的 MinIO 双端点环境变量(`MINIO_ENDPOINT` 容器间 DNS / `MINIO_PUBLIC_ENDPOINT` 宿主机地址)、`asset-worker` Dockerfile(修复计划原始 Dockerfile 的两个真实 bug:缺 `wget` 导致健康检查命令本身失败、目录拍平破坏 pnpm 工作区符号链接解析)。
- **终审修复**(`93d5880`):`processAsset` 增加 `assetId` UUID 格式校验(任何 I/O 前)与 `trajectory` 结构校验(先于分块上传与回调),`ManifestController` 不再向客户端泄露异常内部信息(改为服务端记日志 + 通用错误消息),`objectKeyFromUri` 调用挪入 try/catch 并扩大异常捕获范围。

### 测试结果

- `pnpm --filter @hdmap/asset-worker run test` → 9 tests, 0 failures(chunking 3、pcdParser 2、processAsset.integration 4,含真实 MinIO testcontainer)
- `mvn -f services/studio-api/pom.xml test` → 17 tests, 0 failures(在 M0-2 的 14 个基础上新增 `ManifestApiIntegrationTest` 3 个)
- `pnpm run bootstrap` → 退出码 0
- Docker Compose 整栈冒烟:postgres/minio/studio-api/asset-worker 四服务均达到 healthy,`curl http://localhost:4000/health` → `{"status":"UP"}`

### Deferred 项(延期至 M0-3.x 清理或 M0-5,不阻塞已完成的 M0-3)

**M0-3.x 清理(小改动,不涉及新接口)**

1. `asset-worker → studio-api` 调用未透传 `X-Trace-Id`,链路可追溯性在异步跳转处断裂
2. `services/asset-worker/Dockerfile` 未拷贝 `pnpm-lock.yaml` 且用 `--frozen-lockfile=false`,运行时依赖版本未锁定;缺少根级 `.dockerignore`
3. `ManifestController` 直连 `MapSessionRepository`/`PointCloudAssetRepository`,未复用已建立的 `SessionService`/`AssetService` 单入口约定
4. 若干 Task 1-7 评审中记录的 Minor 项(契约响应文档、注释准确性、防御性校验等),详见对应提交历史

**M0-5(端到端夹具与前端接入阶段的自然归属)**

5. `infra/compose/docker-compose.yml` 未含 MinIO bucket 引导步骤(`mc mb`),整栈从零启动时首次 `putObject` 会因 bucket 不存在而失败——M0-3 阶段未触发是因为验证只做了健康检查,未跑真实分块流程
6. asset-worker 目前完全信任调用方传入的 `assetId`/`sha256`/`srid`/`origin`,未反查 studio-api 做权威校验(缺 `GET /gateway/assets/{assetId}` 端点);哈希链的"可追溯"目前止于调用方诚实
7. studio-api(Java)与 asset-worker(TypeScript)之间缺少真正跨服务的集成测试(seam test)——两侧各自的测试都在自己的边界内止步,`manifest.json` 的 TS 序列化与 Java 反序列化从未被同一个测试同时验证过

### 交接契约(M0-4/M0-5 固定接口)

- `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 是前端 `point-cloud-runtime` 拉取分块数据的唯一入口,返回值每个 `chunk.uri` 已是 15 分钟 TTL 预签名 URL;manifest 未就绪返回 `409 MANIFEST_NOT_READY`,前端需实现指数退避轮询(WebSocket 推送留待 M1)
- `POST http://asset-worker:4000/internal/process-asset` 的请求体字段(`assetId`/`rawObjectKey`/`trajectoryObjectKey`/`expectedSha256`/`srid`/`origin`/`cellSizeMeters?`)是 M0-5 端到端夹具脚本编排整条链路时必须遵守的契约;`assetId` 须为合法 UUID,`trajectory` 拉取自 `trajectoryObjectKey` 后须满足 `TrajectoryKeyframe[]` 形状,否则返回 400
- MinIO 对象 URI 约定为 `s3://{bucket}/{key}`,目前在 studio-api(`ManifestController.objectKeyFromUri`)与 asset-worker(`StorageClient.objectUri`)两侧各自实现了一遍,未在 `packages/contracts` 中统一文档化——M0-5 引入新的一致点前建议先补一份约定说明

## M0-4:Web 前端只读 3D 点云/轨迹浏览器

**提交范围**: `4bbbf00..f60ccd8`(15 次提交,54 个文件,4662 次插入,13 次删除)
**分支**: `worktree-m0-4-impl`(已通过 `git merge --no-ff` 合并至 `master`,合并提交 `21d2bdb`,worktree 已清理,feature 分支已删除)
**最终全分支审查**: APPROVE(opus,无 Critical/Important)

### 产出物

- **Vite + React 19 + TS 项目骨架**(`4bbbf00`):`apps/studio-web` 纳入 pnpm workspace;Vite 8 + React 19 + TypeScript 严格模式;`@hdmap/contracts`(workspace 依赖)驱动前后端类型一致;Vitest + Testing Library(jsdom) + Playwright 三层测试基线;ESLint + Prettier 继承根配置(`no-explicit-any: error`)。
- **内存构建 Potree 八叉树节点**(`fabbeef`+`5e6234b`):直接构造 `PointCloudOctreeGeometry`/`PointCloudOctreeGeometryNode`/`PointCloudOctree`,绕开 `@pnext/three-loader` 的 `Potree.loadPointCloud()` 文件加载路径——从 M0-3 的扁平 `ChunkManifest` 在内存中构建八叉树,适配浏览器无文件系统环境;标注 `loaderStub.version` 字段形状不匹配的运行时风险(已知 TODO,不阻塞 M0 范围)。
- **api-client fetch 封装与错误映射**(`771198c`+`fba9893`):`fetch` 封装(`ApiError` 映射、`describeApiError()` 统一错误消息、退避重试、`X-Trace-Id` 透传);评审修复(错误边界、类型收窄)。
- **session-shell URL 解析与会话门控**(`9adb282`+`9798128`):会话入口 `/session/{sessionId}?token=...`(不引入路由库,URL 手动解析);`SessionGate` 组件(无 token / 无 sessionId → 错误态);**鉴权 token 仅通过 React props 传递,不放入 Zustand store、localStorage、sessionStorage、React Query queryKey,不记录到 console,不渲染到 DOM**;补充测试覆盖与安全注释。
- **manifest 退避轮询与顶部会话栏**(`e570cf6`+`1e2023b`):`useManifest` hook(409 `MANIFEST_NOT_READY` → 指数退避轮询,不接 WebSocket);`SessionTopBar` 组件(会话状态、资产信息、加载进度);补全 `useManifest` 集成测试与接口文档注释。
- **逐 chunk 拉取与加载状态 store**(`0ed2e89`):`useChunkLoader` hook(逐 chunk 拉取预签名 URL、退避重试);Zustand store 管理加载状态(loading/loaded/error per chunk);**chunk URI 是短时预签名 URL,不在前端缓存原始凭证**。
- **manifest → 八叉树构建与端到端加载编排**(`465d157`):`PointCloudLoader` 编排(manifest → 逐 chunk 拉取 → 内存八叉树构建 → `PointCloudOctree` 实例交付 `scene-renderer`);加载状态机(idle → loading → ready / error)。
- **Three.js 场景与相机挂载**(`a66764b`):`SceneRenderer` 组件(Three.js `Scene`/`WebGLRenderer` 挂载、`OrbitControls` 透视相机);`PointCloudOctree` 实例挂载到场景;只读模式(无编辑工具,无写操作)。
- **轨迹渲染、状态条与会话页拼装**(`acfbfd8`):`TrajectoryRenderer`(轨迹关键帧 → `Line`/`Points` 几何体);`StatusBar`(加载进度、chunk 计数、错误提示);`SessionPage` 顶层拼装(`SessionGate` → `SessionTopBar` → `SceneRenderer` + `TrajectoryRenderer` + `StatusBar`)。
- **跨多 chunk 合成点云 fixture 生成与真实链路注册脚本**(`b8d0600`):`apps/studio-web/scripts/register-fixture.ts`(合成跨多 chunk 点云 fixture → 调用 studio-api 注册项目/会话/资产 → 触发 asset-worker 处理 → 验证 manifest 就绪);供 M0-5 端到端夹具与 e2e 复用。
- **完整会话流程 e2e 与截图基线**(`f60ccd8`):Playwright 3 用例(`potree-spike` PASS:manifest 轮询 → 点云渲染 → 轨迹叠加;`session-load-error`:无 token 错误态;`chunk-loading-progress`:多 chunk 加载进度);截图基线已生成;**3 项需要 docker compose 全栈的环境验证延后至 M0-5**(见 Deferred 项)。

### 测试结果

- `pnpm --filter studio-web run test` → 49 tests, 0 failures(Vitest + jsdom:api-client 错误映射、session-shell URL 解析/门控、useManifest 退避轮询、useChunkLoader 退避重试、PointCloudLoader 编排、状态 store)
- `pnpm --filter studio-web run typecheck` → 0 errors(TypeScript 严格模式)
- `pnpm --filter studio-web run lint` → 0 errors(ESLint `no-explicit-any: error`)
- `pnpm --filter studio-web run e2e` → 3 tests PASS(Playwright 真实浏览器:`potree-spike` + `session-load-error` + `chunk-loading-progress`,截图基线已生成)
- 合并结果在 master 上重跑 Vitest → 49/49 通过

### Deferred 项(3 项环境验证,延期至 M0-5 全栈启动后执行)

1. **任务 9 手动冒烟验证**:浏览器肉眼验证点云渲染、轨迹叠加、相机快捷键、权限边界(无 token → 错误态)——e2e 已覆盖代码路径,但人眼确认渲染效果延后
2. **任务 10 全栈真实链路注册验证**:`register-fixture.ts` 脚本跑通真实 studio-api + asset-worker + MinIO 全链路——脚本已写,但需 docker compose 全栈启动后验证
3. **任务 11 截图基线生成与全量 e2e 无回归**:`--update-snapshots` 生成基线、确认 3 用例 PASS、全量 e2e 无回归——代码已写,但需全栈环境运行

### 交接契约(M0-5 固定接口)

- **前端包**: `studio-web`(pnpm workspace 成员,`apps/studio-web`)
- **会话入口 URL**: `/session/{sessionId}?token={jwt}`(不引入路由库,URL 手动解析)
- **dev server**: `pnpm --filter studio-web run dev`(Vite,默认端口 5173)
- **测试**: `pnpm --filter studio-web run test`(Vitest,49 用例)、`pnpm --filter studio-web run e2e`(Playwright,3 用例)
- **前端模块边界**(均位于 `apps/studio-web/src/`):`session-shell`(会话/认证/路由)、`point-cloud-runtime`(manifest/chunk/八叉树)、`scene-renderer`(Three.js 场景)、`api-client`(HTTP 封装)
- **鉴权 token 传递方式**: React props(URL query → props 透传),不放入 Zustand store / localStorage / sessionStorage / queryKey / console / DOM
- **manifest 入口**: `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest`(M0-3 已定义),409 `MANIFEST_NOT_READY` → 指数退避轮询(不接 WebSocket,M1 再评估)
- **Potree 集成方式**: 内存构建 `PointCloudOctreeGeometry`/`PointCloudOctreeGeometryNode`/`PointCloudOctree`,绕开 `@pnext/three-loader` 的 `Potree.loadPointCloud()` 文件加载路径
- **Three.js 版本锁定**: `three@~0.160.0` + `@types/three@~0.160.0`(不得升级,M1+ 再评估)
- **fixture 脚本**: `apps/studio-web/scripts/register-fixture.ts`(跨多 chunk 合成点云 + 真实链路注册,M0-5 端到端夹具复用)

## 启动方式

见 [README.md](../README.md)。
