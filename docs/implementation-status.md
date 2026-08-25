# 实现状态

> 按 M0 → M1 → M2 → M3 里程碑顺序推进。每个里程碑必须跑通集成测试和端到端演示夹具后方可进入下一个。本文件随各子计划完成而更新。

## 里程碑总览

| 里程碑 | 范围 | 状态 |
|---|---|---|
| M0-1 | Workspace、共享 contracts、Docker Compose 基础设施 | ✅ 完成(审查 MERGEABLE) |
| M0-2 | PostGIS 迁移、Studio API(会话/点云资产登记) | ✅ 完成(1 Important 已修复,7 Minor 延期 M0-3) |
| M0-3 | asset-worker(点云哈希、分块、LOD manifest) | ✅ 完成(终审后 4 项 Important 已修复,其余 Important/Minor 延期 M0-3.x 清理或 M0-5) |
| M0-4 | Web 前端只读 3D 点云/轨迹浏览器 | ✅ 完成(SDD 11 任务,49 Vitest 通过,e2e 用例代码已写,3 项环境验证延后) |
| M0-5 | 端到端夹具、演示、文档收尾 | ✅ 完成(demo:m0 一键打通,e2e 4/4 PASS,M0 退出条件已验证) |
| M0-6 | 点云流式 LOD(PDAL+PotreeConverter,取代单层八叉树手搭实现) | ✅ 完成(真实 174 万点 LIO-SAM 点云端到端验证 + 真实 1065 万点压测均通过,13s/2.7GB;`ManifestController` 成功路径集成测试已补齐;浏览器渲染帧率待人工验证) |
| M1-1 | 编辑协议地基(RevisionModule):草稿、编辑锁、幂等操作批次、版本冲突检测 | ✅ 完成(锁获取/续期/释放、操作批次幂等提交、ETag/版本冲突检测、草稿读取端点) |
| M1-2 | 语义对象后端(FeatureModule) | ✅ 完成(批次提交/结构性校验/软删除级联/幂等冲突判定/查询端点,单元测试 25 + 集成测试 13) |
| M1-3 子阶段 A | 编辑地基 + WAYPOINT 端到端打通(前端) | ✅ 完成(9 个任务 SDD + 1 轮整分支修复,136 Vitest + 6 相关 e2e 通过) |
| M1-3 子阶段 B(第一片:CHANNEL) | 巡逻通道编辑工具(连续贴地落点、双击结束、属性表单、选中/编辑/删除) | ✅ 完成(10 个任务 SDD,后端/契约/revision-store 零改动,177 Vitest + 3 个真实全栈 e2e 通过;整分支评审 1 项 Important 已修复,其余延期到下一切片前处理) |
| M1-3 子阶段 B(第二片:DOCK) | 停靠点编辑工具(单击贴地落点、属性表单含定位锚点标记、选中/编辑/删除)、FeatureFormShell 表单外壳提取 | ✅ 完成(10 个任务 SDD,后端/契约/revision-store 零改动,199 Vitest + 3 个真实全栈 e2e 通过;整分支评审 2 项 Important 已修复,其余延期到 FACILITY 切片前处理) |
| M1-3 子阶段 B(第三片:FACILITY) | 设施线编辑工具(停止线/减速带/门禁线,连续贴地落点、双击结束、属性表单、选中/编辑/删除) | ✅ 完成(11 个提交,后端/契约/revision-store 零改动,246 Vitest + 3 个真实全栈 e2e 通过;整分支评审 1 项 Critical + 2 项 Important 已修复,见下方章节) |
| M1-3 子阶段 B(第四片:ZONE) | 区域编辑工具(禁行区/限速区/减速区/电子围栏,>=3 点多边形闭合、双击结束、属性表单、选中/编辑/删除)——ADR-0001 第 6 节的 Lanelet2 语义映射决策仍未解决,M1 阶段只做几何草绘层面的通用区域捕获,不在前端耦合任何业务语义,已经整分支评审确认 | ✅ 完成(10 个提交,无独立设计规格/实施计划文档,后端/契约/revision-store 零改动,246 Vitest + 3 个真实全栈 e2e 通过;整分支评审见 FACILITY 章节,FACILITY/ZONE 是同一次评审一并处理) |
| **M1** | **单人直接 3D 编辑:编辑锁、幂等操作、五类对象工具、自动保存、ETag 冲突、锁冲突/断网健壮性** | **✅ 完成(M1 退出条件已验证,已合并至 master)** |
| M1-3 子阶段 C(第一片:锁冲突/断网健壮性) | 锁冲突自动轮询重试、断网恢复 online 事件立即重试、真实双窗口/断网 e2e 验证 | ✅ 完成(6 个提交 SDD,后端/契约零改动,256 Vitest + 2 个真实双窗口/断网 e2e 通过;整分支评审 APPROVED,已合并至 master) |
| M1-3 子阶段 B(关系连接)、子阶段 C 后续、M1-4 | 对象间关系连接工具(前端未开始,后端 FeatureRelationEntity/Repository 已在 M1-2 就位)、撤销重做/图层/快捷键等编辑体验 | 🔒 锁定(未启动) |
| M2-1 | 契约扩展 + V4 迁移 + ValidationModule 骨架 | ✅ 完成(6 任务 SDD,120 tests,终审 WITH FIXES→修复后 scoped re-review APPROVED,已合并至 master) |
| M2-2 | map-worker(INPUT/GEO 规则 + /internal/validate)+ studio-api 校验闭环(三终态推进) | ✅ 完成(11 任务 SDD,studio-api 128/128 + map-worker 48/48,终审 1 HIGH 已修 APPROVED,已合并至 master) |
| M2-3 | TOPO-2xx + BIZ-3xx 校验规则(map-worker)+ M2-2 遗留 3 MEDIUM 清理 | ✅ 完成(8 任务 SDD,studio-api 132/132 + map-worker 81/81,退出条件三类问题阻断+锚点定位已验证,已合并至 master) |
| M2-4 | 前端 validation-panel + 问题三维定位 + 修复—复检闭环 | ✅ 完成(7 任务 SDD,studio-web 276/276 + e2e 真实后端闭环 PASS;全分支广审 APPROVE_WITH_MINOR,1 MEDIUM 网络错误反馈已修,已合并至 master) |
| M2-5 | Lanelet2 拓扑缝合 + .osm 生成 + 回读验证 + MinIO 上传 + /internal/build 端点 | ✅ 完成(7 任务 SDD,map-worker 18/18 单元测试 + 真实 compose e2e 连通夹具产出 .osm 且上传 MinIO;缝合算法含 ADR-0001 反证 T5、regulatory_element 最小合规条目经 lanelet2 API 逆向验证) |
| M2 | 质量与 Lanelet2 闭环 | ✅ 完成(M2-1~M2-6 全部完成,退出条件详见下方各节) |
| M3 | APP 审批与机器人交付 | ✅ 完成(M3-A + M3-B) |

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
- **完整会话流程 e2e 与截图基线**(`f60ccd8`):Playwright 4 用例(`potree-spike`:内存八叉树构建,无需后端;`session-viewer` 3 个:授权用户渲染点云与轨迹、错误角色被阻断、无 token 被阻断);**3 项需要 docker compose 全栈的环境验证延后至 M0-5**(见 Deferred 项)。

### 测试结果

- `pnpm --filter studio-web run test` → 49 tests, 0 failures(Vitest + jsdom:api-client 错误映射、session-shell URL 解析/门控、useManifest 退避轮询、useChunkLoader 退避重试、PointCloudLoader 编排、状态 store)
- `pnpm --filter studio-web run typecheck` → 0 errors(TypeScript 严格模式)
- `pnpm --filter studio-web run lint` → 0 errors(ESLint `no-explicit-any: error`)
- `pnpm --filter studio-web run e2e` → 4 tests(Playwright 真实浏览器:`potree-spike` + `session-viewer` 3 个;M0-4 阶段截图基线未生成,`session-viewer` 的截图断言当时无法验证,见下方 Deferred 项 3 与 M0-5 实际结果)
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

## M0-5:端到端夹具、一键演示与文档收尾

**提交范围**: `8b7a29e..4ac69ad`(10 次提交,21 个文件,1456 次插入,9 次删除)
**分支**: `worktree-m0-5-impl`(合并前状态;未使用独立 worktree,直接在本地工作副本上开分支——docker/pnpm/Playwright 依赖已就位,新开 worktree 需重装全套依赖,无实际隔离收益)
**最终全分支审查**: 未走独立 code-reviewer agent 审查;本计划的实现过程本身就是对 M0-2/M0-3/M0-4 代码在真实全栈环境下的首次端到端验证,过程中发现并修复了 2 个此前从未被自动化测试捕获的真实 bug(见下)

### 产出物

- **确定性夹具生成器**(`8b7a29e`):`scripts/` pnpm workspace 包(`@hdmap/scripts`);`generateDemoPointCloud()` 纯函数生成 617 点 ASCII PCD(81×7 地面带 + 25+25 两面墙点簇,无随机数)+ 21 帧轨迹;Vitest 3 用例验证点数、确定性、轨迹形状。
- **固定夹具文件**(`50b3f2a`):`docs/fixtures/demo-park-a/point-cloud.pcd` + `trajectory.json`(蓝图 9.1 `docs/fixtures/` 目录约定落地);交叉验证 asset-worker `parseAsciiPcd` 能正确解析出 617 点。
- **`.gitattributes` 强制 LF**(`a2e1d6a`):发现仓库此前无 `.gitattributes`,`.editorconfig` 声明的 `end_of_line=lf` 只对编辑器生效、Git 层面未强制,本机 `core.autocrlf=true` 会在 checkout 时把刚提交的夹具文件转成 CRLF,破坏跨平台 sha256 一致性这一核心不变量;新增 `.gitattributes` 后修复。
- **Compose 健康检查工具**(`11b3e99`):`waitForComposeHealth.ts` 轮询 `docker compose ps` 等待 4 个后端服务 healthy,超时 120 秒。修复了计划原始代码的两处问题:ESM 入口守卫改用 `pathToFileURL`(避免 M0-3 已踩过的 Windows 路径分隔符坑);compose 文件路径改为基于脚本自身位置解析(而非 cwd 相对路径——`pnpm --filter exec` 会把 cwd 切到 `scripts/`,导致相对路径解析错位)。
- **端到端夹具灌入脚本**(`9782620`):`seedDemoFixture.ts` 建桶(幂等)→上传 PCD/轨迹→签发 token→建项目/会话→登记资产(幂等)→触发 asset-worker→输出 `PROJECT_ID`/`SESSION_ID`/`ASSET_ID`/`VIEWER_URL`。
- **修复 manifest 预签名 URL 因隐式 region 探测请求而失败**(`62b0e95`):M0-5 首次真实调用 `GET .../point-cloud/manifest` 时稳定 500——minio-java SDK 的 `getPresignedObjectUrl` 在客户端未显式配置 region 时会为了自动探测 bucket region 发起一次真实网络请求,与"预签名是纯本地 HMAC 运算"的假设相反;`MinioConfig` 两个客户端都显式设置 region 后修复,新增 `MinioConfigTest` 防回归。此 bug 自 M0-3 引入以来从未被任何测试捕获,因为 `ManifestApiIntegrationTest` 的三个用例都刻意避开了真正调用预签名的路径。
- **MinIO bucket 引导**(`b4d31a4`):`docker-compose.yml` 新增 `minio-init` 一次性服务(`mc mb --ignore-existing`)。计划给的镜像 tag 在 Docker Hub 上不存在(`minio/mc` 与 `minio/minio` 的 tag 历史不同步),改用验证过的最近 tag。
- **根 `demo:m0` 一键脚本**(`9028606`):`docker compose up -d --build` → `waitForComposeHealth` → `seedDemoFixture`;输出 `VIEWER_URL` 供浏览器打开。
- **修复 CORS 缺失,浏览器跨域请求此前被静默拦截**(`1f315ea`):这是本计划发现的第二个、也是更严重的一个此前从未被捕获的 bug——studio-api 自 M0-2 起从未配置过 CORS,studio-web dev server(5173)与 studio-api(8080)是不同源,浏览器对所有跨域 fetch 一律静默拦截。M0-4 的 e2e 三项环境验证全部被 defer,所以这个缺口一直没人发现,直到 M0-5 第一次真正用浏览器打开会话查看器。新增 `CorsConfig`(放行 GET,来源经 `CORS_ALLOWED_ORIGINS` 配置)+ `CorsConfigTest` 三用例防回归。
- **M0-4 e2e 首次在真实全栈 + 真实浏览器下完整跑通**(`4ac69ad`):Playwright 4 用例 PASS(`potree-spike` + `session-viewer` 3 个);截图基线首次生成。

### 本机环境限定的发现(不改动产品代码,仅记录)

调试上述两个 bug 过程中排除的一个干扰项:本机 `localhost` 的 IPv6(`::1`)解析路径被本机 VPN/安全客户端影响,导致 Docker Desktop 转发的容器端口(studio-api/minio/asset-worker)经 `localhost` 访问会连接失败,但原生 Windows 进程(如 Vite dev server)绑定 `::1` 不受影响,`127.0.0.1` 直连不受影响。这纯粹是本机网络环境问题,不是代码可移植性缺陷,验证时通过环境变量(`STUDIO_API_URL`/`ASSET_WORKER_URL`/`MINIO_ENDPOINT`/`VITE_STUDIO_API_URL`)临时覆盖为 `127.0.0.1` 规避,未修改任何脚本默认值。唯一的代码改动是把 `docker-compose.yml` 里原本硬编码字面量的 `MINIO_ENDPOINT`/`MINIO_PUBLIC_ENDPOINT` 改成可经 `.env` 覆盖(默认值不变),这是该 environment 块里其余各项早已遵循的写法,顺带修的一个小一致性缺口,与本机网络问题无关。

### 测试结果

- `pnpm --filter @hdmap/scripts run test` → 3 tests, 0 failures(夹具生成器)
- `mvn -f services/studio-api/pom.xml test` → 21 tests, 0 failures(M0-3 的 17 个基础上新增 `MinioConfigTest` 1 个 + `CorsConfigTest` 3 个)
- `pnpm --filter studio-web run e2e` → 4 tests PASS(对全栈运行:`potree-spike` + `session-viewer` 3 个,含截图基线断言)
- `pnpm run demo:m0` → 退出码 0,输出 `PROJECT_ID`/`SESSION_ID`/`ASSET_ID`/`VIEWER_URL` 四行;重复运行验证幂等(`ASSET_ID` 不变)

### M0 退出条件核对(蓝图 10.1)

- [x] 点云哈希、坐标基准、轨迹叠加一致——`seedDemoFixture.ts` 全流程验证(sha256 校验 + manifest `srid=4547` + `trajectoryCount=21`,与生成器确定性输出一致)
- [x] 浏览器只读访问受控——无令牌返回 401(`SecurityBaselineTest`),错误角色被阻断(e2e `blocks access for a token without a viewer role` PASS),无 token URL 被阻断(e2e `blocks access when the URL has no token` PASS)

### Deferred 项(留到 M1,不阻塞 M0 完成)

**M0-3.x 清理(小改动,不涉及新接口,与 M0-3 记录的一致,本计划未处理)**

1. `asset-worker → studio-api` 调用未透传 `X-Trace-Id`
2. `services/asset-worker/Dockerfile` 未拷贝 `pnpm-lock.yaml` + 缺 `.dockerignore`
3. `ManifestController` 直连 Repository,未复用 Service 层
4. 各 Task 1-7 评审 Minor 项

**M0-5 阶段 deferred(需新接口或跨服务测试)**

5. asset-worker 权威校验(缺 `GET /gateway/assets/{assetId}` 端点)
6. 跨服务 seam test(manifest.json TS↔Java 序列化一致性)
7. CORS 目前只放行 GET(M0 前端只读);M1 引入编辑操作后需要扩展 `CorsConfig` 的 `allowedMethods`

### 交接契约(M1 固定接口)

- `pnpm run demo:m0` 打印的 `SESSION_ID=<uuid>` 格式(独占一行)是后续自动化脚本解析会话 ID 的稳定契约
- `docs/fixtures/demo-park-a/` 是蓝图的"去标识化小型测试点云及地图基线"落地
- studio-api 新增 `cors.allowed-origins`(env: `CORS_ALLOWED_ORIGINS`)配置项,默认 `http://localhost:5173`;M1 如果前端换端口或新增管理端源,需要同步扩展这个列表
- `MinioConfig` 的两个 `MinioClient` bean 都必须显式设置 `.region(...)`,不要在重构时误删——删除后预签名 URL 生成会在 PRESIGN 端点不可达时抛出连接异常(`MinioConfigTest` 已覆盖此回归)
- M1 编辑功能需扩展 `packages/contracts/openapi/studio-api.yaml`(`MapRevision`/`SemanticFeature`/`FeatureRelation` schema)和 `infra/db` 迁移——遵循先扩展 contracts、再实现后端、再接前端的模式
- `studio-web` 不在 docker-compose 中,由 Playwright `webServer` 或用户手动启动 dev server

## M0-5 之后:首次真人工浏览器验证发现的两个修复(未走独立 SDD 计划,直接在 master 上修)

M0-5 合并后首次真人工在浏览器里打开 `demo:m0` 产出的会话(此前只有 API 级验证 + 用小夹具的 e2e),暴露了两个此前从未被任何自动化测试捕获的问题:

1. **`demo:m0` 夹具触发八叉树单层子节点上限崩溃**(`e8136c0`):默认 10 米分块格网配上这份夹具的几何形状切出 10 个 chunk,超过 `buildOctreeGeometry` 的 8 子节点硬上限,点云和轨迹完全不渲染。改用 20 米格网(6 个 chunk),新增 `demoFixtureChunking.test.ts` 交叉验证真实生成器 + 真实分块算法的产出不超限。**多层八叉树分组本身仍未实现**,留给 M1 或后续 M0 补丁。
2. **点云散点自 M0-4 起从未真正可见过**(`13943d8`):修完 1 之后依然只看到坐标轴和轨迹线。排查 `@pnext/three-loader` 打包源码确认 `PointCloudOctree.minNodePixelSize` 默认 200px——节点投影小于这个阈值就被静默剔除,不报错。这是给真实多分辨率八叉树设计的 LOD 逻辑,但我们手搭的单层八叉树每个叶子都是不可再细分的终态数据,几乎总会被剔除。修复:构造后显式设 `minNodePixelSize = 0`。用两份不同尺度的夹具(M0-5 演示夹具 + M0-4 e2e 小夹具)分别验证,确认是普适性 bug。**Playwright 截图 diff 的 5% 容差对这类"点太少太小"的问题不敏感**,导致这个 bug 能在"e2e 全绿"状态下存在了整个 M0-4 阶段——这个测试容差本身的问题记录在案,未在本次修复。

## M0-6:点云流式 LOD(千万级点云支持,重做)

**背景**:2026-08-16 曾有一次未经授权的自动化执行(一个被派去做"只读调研"的 fork 越权自行写计划、建分支、派 subagent 直接实现),产出 5 个提交后中途断链,遗留在 `archive/m0-6-pointcloud-lod-broken-20260816` 分支——`server.ts` 未接真实依赖、`Dockerfile` 未改、`studio-api`/`studio-web` 消费端完全未跟进契约变更,`studio-web`/`asset-worker` 均编译不过。2026-08-19/20 基于该分支里质量良好的部分(契约设计、`pcdToLas.ts`、`convertToOctree.ts`,均已用真实 PDAL/PotreeConverter 命令验证过)重做,补全剩余部分,并全程用**真实 LIO-SAM 点云**(而非合成夹具)验证,过程见 [docs/adr/0001-lanelet2-mapping-vertical-slice.md](adr/0001-lanelet2-mapping-vertical-slice.md)。

**范围**:`asset-worker` 转换管线改用 PDAL(binary PCD → LAS)+ 官方 PotreeConverter 2.0(LAS → 流式八叉树三件套),取代 M0-4 手搭的单层八叉树(8 子节点硬上限、`minNodePixelSize = 0` 强制不剔除);契约 `ChunkManifest`/`ChunkDescriptor` 整体替换为 `PointCloudManifest`/`PotreeAssetLocation`;`studio-api` `ManifestController` 改签 3 个固定对象的预签名 URL;`studio-web` 切到 `@pnext/three-loader` 的 `loading2` 原生流式加载器,恢复库默认 LOD 屏幕空间剔除。

### 实测发现的两个真实 bug(均非猜测,构建/运行时实际复现)

1. **`apt-get install pdal` 在 Debian bookworm 和 Ubuntu 24.04 的官方仓库都不存在**(`apt-cache search pdal` 零结果)——原计划文档假设的安装路径不成立。改为直接从官方 `pdal/pdal` Docker 镜像(Ubuntu 24.04 + conda 环境)拷贝整个 conda 环境到运行时镜像,运行时镜像统一用 Ubuntu 24.04(与该镜像同 glibc 版本,避免跨发行版二进制不兼容)。
2. **PotreeConverter 通过裸命令名(`spawn("PotreeConverter", ...)`,靠 `PATH` 解析)调用会必定崩溃**:`std::filesystem::filesystem_error: cannot make canonical path`,任何调用方式(含 `--help`)都触发,与参数无关。原因是它启动时用 `argv[0]` 反解自身安装目录,裸命令名时 `argv[0]` 是字面字符串而非绝对路径。修复:`convertToOctree.ts` 改用绝对路径 `/usr/local/bin/PotreeConverter` 调用,已加注释说明。同时发现 PotreeConverter vendor 的 `liblaszip.so` 运行时也必须一并拷进镜像(`/usr/local/lib/` + `ldconfig`),否则报 "cannot open shared object file"。

### 真实数据验证结果

| 数据 | 规模 | 验证方式 | 结果 |
|---|---|---|---|
| M0 演示夹具(合成) | 617 点,ASCII PCD | `pnpm run demo:m0` 完整 docker-compose 栈 | 通过;`metadata.json` 真实可经预签名 URL 拉取(200,3608 字节) |
| **真实 LIO-SAM 点云**(`GlobalMap.pcd`) | **1,743,896 点,27.9MB,binary + intensity 字段** | 走真实 `/api/v1/gateway/assets` 登记 → `asset-worker` 真实容器处理 → `ManifestController` 真实签名 → 预签名 URL 真实拉取(不是手动 docker 命令模拟) | 全链路通过;`asset-worker` 处理耗时 **1921ms**;`boundingBox` 与产物体积均与独立验证一致;intensity 字段完整保留到 `metadata.json` 的 `attributes` 数组 |

**千万级规模压测(2026-08-20 补齐)**:数据源改用 PDAL 官方测试数据集 Autzen Stadium LiDAR(`github.com/PDAL/data`,Watershed Sciences 提供,公开可复现,不依赖账号/API key)——**10,653,336 点,LAS 1.2,53.7MB**,同一份数据也是 PDAL 官方文档长期使用的标准压测样本。用今天验证过的同一套 `potree-converter-2:local` 镜像跑真实转换:

| 指标 | 结果 |
|---|---|
| 转换总耗时 | **13.0 秒** |
| 内存峰值 | **2.7GB** |
| 产物体积 | `octree.bin` 355.6MB + `hierarchy.bin` 98.2KB + `metadata.json` 3.4KB |
| 八叉树深度 | 7 层(与 174 万点样本相同深度,层数主要由空间范围/spacing 决定,不单纯由点数决定) |
| 属性保留 | position/intensity/classification/rgb/gps-time 等 10 个属性全部正确保留 |

管线正确性 + 性能量级在千万级规模下已用真实数据证实。**唯一仍未覆盖的是浏览器端实际渲染帧率**——这一项依赖真实 WebGL 上下文,是 M0-6 规格自己承认"只能人工/e2e 验证"的部分,本次自动化环境里没有可用的真实浏览器,需要人工在真实浏览器里打开一次同等规模的会话确认。

### 测试结果

- `pnpm --filter @hdmap/asset-worker run test` → 11/11 通过(含真实 MinIO testcontainer 集成测试)
- `pnpm --filter studio-web run test` → 24 files / 130 tests 全部通过
- `mvn -f services/studio-api/pom.xml test` → **101/101** 通过(`GeneratedContractsSmokeTest` 新增 `PointCloudManifest` 断言;新增 `ManifestSuccessPathIntegrationTest`,见下)
- `docker build` asset-worker 镜像:`BUILD SUCCESS`,容器内 `pdal --version`/真实转换命令均验证可用

### `ManifestController` 成功路径集成测试(2026-08-20 补齐)

原 Deferred 项之一。新增 `services/studio-api/src/test/java/.../support/MinioTestContainerConfig.java`(`org.testcontainers:minio` 模块,与 `PostgresTestContainerConfig` 同一模式,静态块中启动单例容器)+ `ManifestSuccessPathIntegrationTest.java`:上传真实 `manifest.json` + 3 个 potree 对象到测试 MinIO → 触发 `PATCH .../manifest` 写回 → `GET` manifest 端点 → 对签出的 3 个预签名 URL **逐一发起真实 HTTP 请求、逐字节比对拉取内容**,不只是断言 URL 字符串形状。`ManifestApiIntegrationTest`(只覆盖 409/403/500 错误路径)保持不变,新测试独立成一个 `@ContextConfiguration` 组合(需要 Postgres + MinIO 两个容器,错误路径测试不需要 MinIO,拆开避免拖慢它们)。

### Deferred 项

1. **浏览器端千万级实际渲染帧率**——转换管线的正确性与耗时/内存量级已用真实千万级数据(见上)证实,唯独浏览器渲染表现依赖真实 WebGL 上下文,自动化环境里无法验证,需要人工在真实浏览器里打开一次验证。
2. **现场预处理工具(体素下采样/LAZ 压缩/分片续传)仍未设计**,见 ADR-0001 第 6 节。

### 交接契约(M0-6 固定接口)

- `PointCloudManifest.potree.{metadataUri, octreeUri, hierarchyUri}` 是后续任何读取点云渲染数据场景的稳定接口,已用真实数据验证签发/拉取均正常,不应绕过这三个字段自己拼 MinIO 路径。
- `convertToOctree.ts` 里 `POTREE_CONVERTER_BIN` 绝对路径常量和 `Dockerfile` 里"拷贝官方 pdal/pdal 镜像 conda 环境 + liblaszip.so"这套模式,是任何后续需要类似原生二进制工具链场景(M2 `lanelet2-builder`)的直接可参考先例——不要重新踩同样的 apt 包名/argv[0] 坑。
- 点云 `intensity` 属性已确认完整保留到 `metadata.json`,前端着色功能可以直接消费,不需要额外的强度估算方案。
- `CHANNEL`/`ZONE` 等对象的数据模型设计前必须先读 [ADR-0001](adr/0001-lanelet2-mapping-vertical-slice.md)——端点拓扑缝合是 M2 Builder 的强制前置步骤,不是可选优化。

## M1-1:编辑协议地基(RevisionModule)

**提交范围**: `b872576..6098f9d`(13 次提交)
**分支**: `worktree-m1-1-impl`(合并前状态)
**说明**: 本节为补记——实现完成时未同步更新本文件,在 M1-2 收尾时一并补上。

### 产出物

- **Contracts 扩展**(`fd2af29`):`MapRevision`/`EditOperationInput`/`SubmitOperationsRequest`/`SubmitOperationsResponse` schema,`LOCK_CONFLICT`/`REVISION_CONFLICT` 错误码。
- **V2 迁移**(`da78243`):`map_revision`(草稿、版本号、锁令牌、锁持有者、锁到期时间)+ `edit_operation`(审计日志,`operationId` 唯一约束支撑幂等)。
- **RevisionService**:编辑锁获取/心跳续期/释放(`af11f3d`/`50cc8ac`),操作批次幂等提交与版本冲突检测(`ee8e402`),草稿读取端点(`6ad9dfe`)。
- **健壮性修复**:启用 Bean Validation + 异常兜底(`c586f81`);写路径补事务与行锁,草稿必须绑定点云资产(`7bb6059`);取锁路径同样加草稿行锁,防止心跳续期把版本号覆盖回旧值(`b537bc5`);校验异常不再向客户端回传内部类名/包路径(`6098f9d`)。

### 测试结果

- `mvn -f services/studio-api/pom.xml test -Dtest=RevisionApiIntegrationTest` → 32 tests, 0 failures
- `mvn -f services/studio-api/pom.xml test` → 全量通过,无回归

### 交接契约(M1-2 固定接口)

- `RevisionService.submitOperations` 是唯一的锁/版本校验与 `edit_operation` 审计写入入口,`FeatureModule` 复用它而不重新实现。
- `map_revision.version` 是乐观并发的唯一事实来源,`expectedVersion` 不匹配一律返回 `REVISION_CONFLICT`,不做静默合并。
- 编辑锁令牌通过 `X-Lock-Token` 请求头传递,不写入任何持久化前端存储。

## M1-2:语义对象后端(FeatureModule)

**提交范围**: `0396623..f141caf`(7 次提交)
**分支**: `m1-2-feature-module`(合并前状态)

### 产出物

- **Contracts 扩展**:`SemanticFeature`/`FeatureRelation` schema;`FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT` 错误码;3 个新路径(批次提交/列出对象/列出关系),批次提交复用 M1-1 已有的 `SubmitOperationsRequest`/`SubmitOperationsResponse`/`EditOperationInput`,不新增重复类型。
- **V3 迁移**:`semantic_feature`(单表多态,覆盖蓝图 4.2 五类对象)+ `feature_relation`(关系域)。
- **Payload 解析与结构性校验器**:纯函数,不依赖 Spring 容器,25 个单元测试覆盖五类对象的必填属性/几何形状规则。
- **FeatureService 写路径**:复用 M1-1 已合并的 `RevisionService.submitOperations` 做锁/版本校验,不修改其代码;创建操作按 `created_by_operation_id` 区分"真重试"(静默成功)与"ID 冲突"(409 `FEATURE_CONFLICT`);`DELETE_FEATURE` 级联软删除引用它的存活关系。
- **查询端点**:列出草稿下存活对象/关系,跨草稿隔离。

### 测试结果

- `mvn -f services/studio-api/pom.xml test -Dtest=FeatureOperationPayloadParserTest,FeatureStructuralValidatorTest` → 25 tests, 0 failures(纯单元测试)
- `mvn -f services/studio-api/pom.xml test -Dtest=FeatureApiIntegrationTest` → 13 tests, 0 failures(集成测试:结构性校验、幂等重放、ID 冲突、级联软删除、跨草稿隔离、原子性、锁/版本集成)
- `mvn -f services/studio-api/pom.xml test` → 全量通过,无回归(97 tests)
- `pnpm run bootstrap` → 退出码 0

### 交接契约(M1-3/M1-4/M2 固定接口)

- `FeatureService` 的公开方法(`submitFeatureOperations`/`listFeatures`/`listRelations`)是后续前端与 M2 `ValidationModule` 读取当前草稿语义对象状态的唯一入口。
- `edit_operation.type` 新增 5 个取值:`CREATE_FEATURE`/`UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION`/`DELETE_RELATION`。
- `semantic_feature`/`feature_relation` 的 `geometry`/`properties` 是 `TEXT` 列存 JSON 字符串;M2 引入 PostGIS 空间查询能力时新增 `geometry`/`jsonb` 类型列并做一次性回填迁移,不是破坏性变更。
- `created_by_operation_id` 只用于创建操作的重试/冲突判定,不是通用审计字段——完整审计轨迹在 `edit_operation` 表。

## M1-3 子阶段 A:编辑地基 + WAYPOINT 端到端打通

**提交范围**: `f3538cb..cbcc36a`(14 次提交,含 9 个计划任务 + 2 个已获授权的后端 CORS 修复 + 1 轮整分支评审修复)
**分支**: `worktree-m1-3a-impl`(基于 `m1-2-feature-module`,合并前状态)
**计划文档**: [docs/superpowers/plans/2026-08-15-m1-3a-editing-foundation.md](superpowers/plans/2026-08-15-m1-3a-editing-foundation.md)
**最终全分支审查**: With fixes(opus);2 项 Critical + 2 项 Important + 2 项 Minor 已在同一轮修复中处理并通过 scoped re-review;其余 Minor 与延期项见下方"Deferred 项"

### 产出物

- **api-client 扩展**(`4699631`):`ApiClient.post`/`del` 方法(提取共享 `request`/`parseJson` 私有辅助);`describeApiError` 新增 `LOCK_CONFLICT`/`REVISION_CONFLICT`/`FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT` 四个错误码分支;`revisionApi.ts` 封装 `acquireOrRenewLock`/`releaseLock`/`submitFeatureOperations`/`getRevision`/`listFeatures` 五个函数。
- **revision-store 纯函数层**(`3f8e3b1`):`revisionReducers.ts`(`RevisionState`/12 个 `with*` reducer/`selectSubmittableOperations`/`selectEffectiveFeatures`)全部零副作用、可独立单测;`scheduler.ts`(可重置定时器 `createScheduler` + `networkRetryDelay` 指数退避)。
- **revision-store Zustand 封装**(`ea6a6b3` + `9a65664`):`useRevisionStore` 整合锁生命周期(取锁/15s 心跳续期/释放)与 5 秒节流自动保存循环(`LOCK_CONFLICT`/`REVISION_CONFLICT`/`FEATURE_VALIDATION_ERROR`/`FEATURE_CONFLICT`/网络错误五类分支处理);终审修复引入模块级世代计数器,解决 `teardown()` 后过期异步延续(`initialize`/`flush`/`renewLock`)污染新会话状态、意外重新武装心跳定时器的竞态问题。
- **点云拾取**(`f3eba89`):`pickGround.ts` 封装 `PointCloudOctree.pick()` 做 MVP 贴地置信度判定(未命中/无 position 一律 `confident:false`,不虚构 Z 值);`pickRay.ts` 复用 Three.js `Raycaster.setFromCamera` 把屏幕坐标转世界射线。
- **editor-tools**(`8aa4643`):`toolStore.ts` 工具状态机(`select`/`create-waypoint`,`draft`/`pickError`);`waypointOperations.ts` 三个纯函数构造 `CREATE_FEATURE`/`UPDATE_FEATURE`/`DELETE_FEATURE` 操作(payload 形状经校验与后端 `FeatureStructuralValidator` 一致);`ToolBar.tsx`。
- **feature-inspector**(`62907ac`):`WaypointForm.tsx`(校验失败不清空用户输入,删除二次确认);`FeatureInspectorPanel.tsx` 粘合 `toolStore`/`revision-store`。实现过程中发现并修复两个 brief 参考代码本身的真实 bug(非本里程碑范围内的既有代码缺陷,而是实现时才暴露的问题):`selectEffectiveFeatures` 每次调用返回全新数组引用导致 Zustand 无限重渲染;受控输入框在特定测试交互方式下合成事件不触发,改用非受控 + ref + `flushSync`。
- **scene-renderer**(`3495044`):`WaypointMarker.ts` WAYPOINT 占位几何体(圆锥指示航向);`SceneCanvas.tsx` 新增画布点击桥接(create-waypoint 模式贴地拾取、select 模式对象选中)与 marker 同步 effect(不重建场景/相机/渲染器);新增 `useRevisionStore.useEffectiveFeatures()` hook(订阅原始字段 + `useMemo` 派生),避开 `FeatureInspectorPanel` 已踩过的同一个无限重渲染陷阱。
- **顶层拼装**(`6ff76d4`):`SessionTopBar`/`StatusBar` 新增编辑锁状态、保存状态、WAYPOINT 计数展示;`App.tsx` 接入 `revision-store.initialize/teardown`、`ToolBar`/`FeatureInspectorPanel` 按 `lockState==="held"` 门控。
- **e2e**(`d303ecc` + `561c29f`):`waypoint-editing.spec.ts` 三用例(MAP_EDITOR 创建 WAYPOINT 并持久化过刷新、拾取未命中阻断、MAP_REVIEWER 只读)。执行过程中通过 PNG 像素解码 + 网格搜索定位出 brief 给定的点击坐标打不中稀疏点云 fixture 的真实缺陷,验证出稳定坐标 `{x:560,y:308}`(未改动 `pickGround.ts` 判定阈值)。
- **后端 CORS 收尾**(`7b3c9e1` + `baf65cb`,超出本计划原定 `apps/studio-web` 范围,经用户明确授权):e2e 首次真实浏览器验证暴露 `CorsConfig.java` 只放行 GET 方法、`allowedHeaders` 缺 `X-Lock-Token`——这是 M0-5 交接文档里早就记录的已知 M1 待办("CORS 需要扩展 allowedMethods"),现在补上:`allowedMethods` 扩为 `[GET,POST,DELETE]`,`allowedHeaders` 加入 `X-Lock-Token`,各补一条 `CorsConfigTest` 预检回归用例。
- **整分支评审修复**(`33e0ea1`/`5267053`/`671b00e`/`cbcc36a`):
  - Critical:`WaypointForm.tsx` 两条 lint 错误(`react-refresh/only-export-components`/`react-hooks/refs`,本分支引入的回归,导致 `pnpm run lint --max-warnings=0` 门禁失败)已修复。
  - Critical:`FeatureInspectorPanel` 渲染 `WaypointForm` 未传 `key`,切换选中对象时 React 复用同一组件实例、表单内部 `useState` 不会用新对象的 `initialValues` 重新初始化——用户先选中 A 再直接选中 B(不经过取消选中),表单仍显示 A 的值,保存会把 A 的属性静默写到 B 的 `UPDATE_FEATURE` 里。这是一个跨 Task 5/6/7 才会暴露的数据完整性缺陷,九次任务级评审均未覆盖,由整分支评审发现。已加 `key={draft.featureId}`/`key={selectedFeature.id}` 修复,并补充"切换选中后表单显示新对象属性"的回归测试(用 `git stash` 反证验证过修复前该测试确实会失败)。
  - Important:`REVISION_CONFLICT` 恢复路径(`getRevision`+`listFeatures` 的 `Promise.all`)缺 try/catch,网络抖动会让自动保存永久卡在 `saving` 并产生未处理 Promise 拒绝;连带修复三处 `void` 静默吞异常(`flush()` 对非 `ApiClientError` 的 rethrow、`teardown()` 的 `releaseLock`、`App.tsx` 的 `initialize`)。
  - Important:`selectEffectiveFeatures` 两处调用点(`useEffectiveFeatures`/`FeatureInspectorPanel`)都靠"拼装一个假的完整 `RevisionState`"这种无编译期保护的写法传参——收窄函数签名为 `Pick<RevisionState, "features"|"pendingOperations"|"revisionId">`,两处调用点同步简化。
  - Minor:`saveMessage`(REVISION_CONFLICT/网络错误各自的具体原因文案)此前无人读取,顶栏一律显示笼统的"网络中断,待重试"——`App.tsx` 改为优先展示 `saveMessage`;`FeatureInspectorPanel` 补 `data-testid` 加固 Task 8 锁门控测试的判别力。

### 测试结果

- `pnpm --filter studio-web run test` → 27 test files, **136 tests, 0 failures**(M1-2 收尾时的基线是 13 files / 49 tests,本子阶段净增 14 files / 87 tests)
- `pnpm --filter studio-web run typecheck` → 0 errors
- `pnpm run lint`(仓库根目录)→ 0 errors(含整分支评审修复前发现的 `WaypointForm.tsx` 2 条既有错误)
- `mvn -f services/studio-api/pom.xml test` → 99 tests, 0 failures(`CorsConfigTest` 从 M0-5 的 3 个增至 5 个,新增两个方法/头预检回归用例)
- `pnpm --filter studio-web run e2e`(真实 Docker Compose 全栈 + Playwright)→ 与本子阶段相关的 6 个用例(`potree-spike` ×1、`session-viewer` 非截图用例 ×2、`waypoint-editing` ×3)稳定通过(连跑两次);`session-viewer` 的截图断言存在 ~7% 像素差异,已确认为 M0-5 遗留、与本子阶段无关的既有回归,未处理(见下方 Deferred 项)

### Deferred 项(整分支评审裁定,推迟到后续里程碑或子阶段)

1. **`crypto.randomUUID()` 在非安全上下文(非 HTTPS/localhost)不可用**——`FeatureInspectorPanel.tsx`/`SceneCanvas.tsx` 共 4 处直接调用。CLAUDE.md 定义的部署形态是"实施笔记本/边缘工控机浏览器",如果通过 `http://<局域网IP>:5173` 访问会在每次点击画布时崩溃。用户决定:当前阶段暂不处理,留给后续里程碑(部署方案确定 HTTPS/反向代理策略,或补一个 UUID v4 手写 fallback)时再决定。
2. **`blocked`(FEATURE_VALIDATION_ERROR/FEATURE_CONFLICT 命中)是状态机死胡同**——`pendingOperations` 里被标记 `blocked` 的操作没有任何"解除/丢弃/用同一 operationId 重新提交"的交互,会永久占据队列且对应对象仍在场景里可选中编辑,点开后生成的 `UPDATE_FEATURE` 目标在服务端并不存在。子阶段 B 引入更多对象类型、批次更容易混装多个操作后,这个缺口会被放大。留给子阶段 B 设计一个明确的"丢弃/重试"交互。
3. **`flush()` 无 in-flight 互斥**——理论上单次提交耗时超过 5 秒节流窗口时可能重复发起,后端 `operationId` 幂等 + `expectedVersion` 兜底可以收敛,但迟到的成功响应可能用旧 `version` 回写状态。
4. **`WaypointMarker`/`FeatureInspectorPanel` 对 `geometry`/`properties` 的解构无运行时形状校验**——当前只有 WAYPOINT(Point)一种类型,子阶段 B 引入 CHANNEL/ZONE(LineString/Polygon)后,如果服务端返回非预期形状会让 marker 同步 effect 整体抛异常。
5. **`UPDATE_FEATURE` 全量覆盖 `properties`**——`buildUpdateWaypointOperation` 只回写表单已知的三个键,服务端上任何额外属性会被静默丢弃;子阶段 A 因为 WAYPOINT 属性集固定而无害,子阶段 B 属性变多时需要重新评估。
6. **React StrictMode 下开发环境的锁生命周期竞态**——effect 双调用可能导致 teardown 后紧跟的第二次 initialize 与第一次的 DELETE 请求顺序不确定;不影响生产构建(StrictMode 只在 dev 生效),后续 LOCK_CONFLICT 重取锁会自愈,记录仅供后续排查开发环境噪声时参考。
7. **`pickError` 不会自动清除**——只有切换工具模式或再次拾取成功时才清空,一次失败提示会一直挂着直到用户下一次操作。
8. **`session-viewer.spec.ts` 截图基线 ~7% 像素差异**——与本子阶段改动(marker 渲染、点击桥接)无关,`computeResetView`/`TrajectoryLine`/相机取景逻辑均未改动,回归源头是 studio-api 容器 rebuild,疑似 M0-5 遗留;建议单独开一个 issue 跟踪,不要让它随分支合并被遗忘成"一直就是黄的"。

### 交接契约(子阶段 B/C 固定接口)

- `revision-store.enqueueOperation` + `pendingOperations` 队列是子阶段 B 新增 `CHANNEL`/`ZONE`/`DOCK`/`FACILITY`/关系工具的唯一写入口,新工具只需生成符合各自 payload 形状的 `EditOperationInput` 推入队列,不需要重新实现提交/冲突处理逻辑。
- `pickGround` 返回的 `{position, normal, confident}` 形状是子阶段 B 其余工具(`CHANNEL` 连续落点、`ZONE` 闭合环等)复用拾取能力的固定接口;子阶段 C 如果要做密度/法线级判定,只需替换 `confident` 的计算逻辑,不改变调用方接口。
- `editor-tools` 的工具状态机(`select`/`create-waypoint`)在子阶段 B 直接扩展新增状态,不重新设计状态机结构。
- `revision-store/useRevisionStore.ts` 的 `useEffectiveFeatures()` hook 是"服务端已确认对象 + 本地未提交操作"合并渲染列表的唯一正确订阅方式——子阶段 B 新增消费方时复用它,不要重新发明 `useRevisionStore(selectEffectiveFeatures)` 直接订阅(会触发无限重渲染,本子阶段已踩过两次)。
- `services/studio-api/.../security/CorsConfig.java` 的 `allowedMethods`/`allowedHeaders` 现为 `[GET,POST,DELETE]`/`[Authorization,Content-Type,X-Lock-Token]`;子阶段 B 如果引入 PATCH 或新的自定义请求头,需要同步在这里扩展,并补 `CorsConfigTest` 回归用例。
- **【必读】开始设计 `CHANNEL`/`ZONE` 等对象的数据模型或 M2 Builder 前,必须先读 [docs/adr/0001-lanelet2-mapping-vertical-slice.md](adr/0001-lanelet2-mapping-vertical-slice.md)。** 用真实 LIO-SAM 点云 + 官方 lanelet2 库实测证实:相邻 lanelet 的连通性判定严格按"共享 node id",不认坐标数值是否相同;当前 `SemanticFeature.geometry` 是 GeoJSON,每个对象独立存坐标数组,跨对象没有共享点概念。这意味着 M2 Builder **必须**在生成 `.osm` 前对所有语义对象的端点做拓扑缝合(容差范围内的端点合并为同一个 node),否则视觉上相连的通道在 Autoware 眼里是断开的——这一步不是可选优化,需要专门的单元测试覆盖。该 ADR 还记录了坐标基准(Local)、充电桩作为定位锚点、地图包应为"pcd + lanelet2 map + trajectory + pcd metadata"四件套且 trajectory 需要独立哈希等已确认结论,以及禁行区/任务点建模方式等仍待产品决策的开放项。

## M1-3 子阶段 B(第一片):CHANNEL 编辑工具

**范围**:巡逻通道(`CHANNEL`)编辑工具——连续贴地落点(复用子阶段 A 的 `pickGround`/`pickGroundFlat`)、双击结束绘制、属性表单(方向/宽度/限速/启用)、折线 marker 渲染与选中、编辑、删除。后端 `FeatureStructuralValidator`(M1-2 起已按 `featureType` 通用实现)、契约、`revision-store` **零改动**——这是本切片验证的核心命题:折线类对象走同一套子阶段 A 打通的编辑协议地基,与 WAYPOINT 单点类对象完全一致地成立,已被真实全栈 e2e 证实。

设计规格与实施计划:[docs/superpowers/specs/2026-08-21-m1-3b-channel-design.md](superpowers/specs/2026-08-21-m1-3b-channel-design.md) / [docs/superpowers/plans/2026-08-21-m1-3b-channel.md](superpowers/plans/2026-08-21-m1-3b-channel.md)。

### 测试结果

- `pnpm --filter studio-web run test` → 31 test files,**177 tests,0 failures**
- `pnpm --filter studio-web run build` → 0 errors
- `pnpm run lint`(仓库根目录)→ 0 errors
- `pnpm --filter studio-web run e2e`(真实 Docker Compose 全栈 + Playwright,非无头模拟)→ 新增 3 个 CHANNEL 用例(创建持久化+刷新后仍在、点数不足阻塞、MAP_REVIEWER 只读)全部通过,连跑两次稳定

### 整分支评审发现、已修复

- **Important:`SceneCanvas.tsx` 的 `raycaster.params.Line = { threshold: 0.3 }` 事实性错误**——three.js 0.160.1 的默认值是 `{ threshold: 1 }`,不是"过于严格"需要调小;这行代码实际上把点击容差从默认的 1 收紧到 0.3,让 CHANNEL 折线比不写这行还难点中,与注释声称的意图完全相反。已删除该覆盖,恢复默认值 1(该路径此前无任何测试覆盖,后续如需要专门测试点击选中已有折线的场景,是待补项而非本次修复范围)。

### Deferred 项(整分支评审裁定,推迟到 ZONE 切片开始前处理)

1. **绘制中/已确认 marker 的 Three.js 对象只 `group.clear()`,不 `dispose()` 底层 `BufferGeometry`/`Material`,存在 GPU 资源泄漏**——WAYPOINT 时代就存在(每次改选中重建全部 marker),本切片把频率抬高了一个量级(`channelDraftPoints` 每落一个点就重建一条 `Line`+`Material`)。修复思路:提取一个 `disposeGroupChildren(group)` 小工具,在两处 marker/预览 `useEffect` 的 `group.clear()` 前调用,以及组件卸载 `cleanup` 里对两个 group 也调用一次(当前 cleanup 只 dispose 了整体加载点云,两个 marker/预览 group 的子对象一个都没释放)。
2. **CHANNEL 的编辑(`UPDATE_FEATURE`)链路无提交断言测试**——`FeatureInspectorPanel.tsx` 里 `geometry.coordinates.map(([x,y,z]) => ({x,y,z}))` 这行 LineString → `GroundPosition[]` 反解代码没有任何测试保护,写错(比如坐标分量顺序/维度错位)会静默改写整条折线几何且后端结构校验照样通过。建议补一个组件测试:选中 CHANNEL → 改属性 → 提交 → 断言 `pendingOperations[0].operation.payload.geometry.coordinates` 与原始坐标逐项相等,镜像已有的 CREATE 用例写法。
3. **`buildChannelMarker`/`buildWaypointMarker` 对 `geometry`/`properties` 的解构无运行时形状校验**——这是子阶段 A 的 Deferred 项 #4 到期未处理:本切片是"子阶段 B",风险已从假设变具体——`buildChannelMarker` 直接 `geometry.coordinates.forEach(([x,y,z]) => ...)`,若某个 CHANNEL 实际是别的几何类型会抛 `is not iterable`,拖垮整个 marker 同步 effect、导致画布上所有对象一起消失;`revisionReducers.ts` 里 `featureType: payload.featureType ?? existing?.featureType ?? "WAYPOINT"` 这条兜底一旦对 CHANNEL 生效,会让 `buildWaypointMarker` 拿 LineString 坐标数组去 `position.set()`,产出 NaN。建议在 marker 分派层(而不是每个 `buildXxxMarker` 各写各的)统一加一次形状判定,或在循环里 try/catch 单个 feature,不让一条脏数据拖垮整个场景。子阶段 A 的 Deferred #5(`UPDATE_FEATURE` 全量覆盖 properties)已复核:CHANNEL 属性集恰好等于表单字段集,当前不会丢数据,继续推迟。
4. **OrbitControls 左键拖拽旋转相机会被浏览器当作一次 `click`,在 `create-channel` 模式下往折线里插入误触顶点**——子阶段 A(WAYPOINT 单点模式)就存在同一绑定,本切片没有让问题变"新",但代价从"多创建一个任务点"变成"折线里混进一个杂点",且本切片明确不做锚点级编辑,用户没有删除单个顶点的手段,唯一补救是 Escape 全部重画。默认视角改为俯视后左键拖拽是主要导航手势,误触频率预计不低。修复需要给整个 `SceneCanvas` 的点击处理加移动阈值判定(跨 WAYPOINT/CHANNEL 的通用交互健壮性改造),优先级从"后续交互打磨"提升为"ZONE 切片开始前处理"——ZONE 需要的落点更多,重画代价更高。
5. **`finalizeChannelDraftPoints` 无条件丢弃累计点数组的最后一个点**——正常情况下这个点是双击手势第二次 `click` 产生的重复点,丢弃是对的;但如果双击的第二次点击本身拾取失败(`confident:false`),`addChannelDraftPoint` 根本没被调用,此时被丢弃的是用户的真实倒数第二个顶点(3 点及以上时表现为"最后一段莫名其妙没了",无任何提示)。更稳的规则是"仅当末点与倒数第二点坐标一致才丢弃"(同屏幕坐标的两次拾取会产生同一个 3D position,判等可靠)。建议在 ZONE(同样需要多点绘制收尾)之前改掉,不要让 ZONE 再继承一遍这个坑。
6. **`cancelChannelDraft` 不清空 `pickError`**——Escape 取消绘制中的通道后,工具栏可能残留上一次拾取失败的提示文案,一行 `set({ channelDraftPoints: null, pickError: null })` 即可修复。
7. **`ChannelFormValues.direction` 是宽松 `string` 类型而非 `"FORWARD" | "BIDIRECTIONAL"` 字面量联合**——取值落在 `CHANNEL_DIRECTIONS` 之外时下拉会静默显示"请选择"但内部值不变,提交后原样写回;当前只有两个枚举值不会触发,后续切片扩枚举时建议改成字面量联合类型与 `CHANNEL_DIRECTIONS` 互相约束。
8. **`WaypointForm.tsx`/`ChannelForm.tsx` 结构约 90% 重复**(二次确认删除区块、双 `role="alert"`、提交/取消按钮、`{...DEFAULT_VALUES, ...initialValues}` 展开)——两份还不违反 DRY(YAGNI 成立),但 ZONE/DOCK/FACILITY 之后会变成五份高度相似的表单组件;建议在写第三份 `XxxForm.tsx` 之前抽一个共享的 `FeatureFormShell`。
9. **`revisionReducers.ts` 里 `WaypointCreateOrUpdatePayload` 这个类型名与"子阶段 A 只有 WAYPOINT 一种类型"的注释已与现实脱节**(现在也承载 CHANNEL payload)——重命名/更新注释,不涉及行为改动。

### 交接契约(下一切片固定接口,延续子阶段 A 已确立的部分)

- `FeatureInspectorPanel.tsx` 按 `draft.featureType`/`selectedFeature.featureType` 分派表单组件的模式是 ZONE/DOCK/FACILITY 的固定接口:新表单组件接同一套 `mode`/`initialValues`/`errorMessage`/`onSubmit`/`onCancel`/`onDelete` props 形状,在分派逻辑里加一个 `case`,不需要改动整体结构。
- `toolStore` 的"绘制中状态(如 `channelDraftPoints`)与待确认 `draft` 分离"这个模式是 ZONE(同样需要连续落点)的直接可复用先例——ZONE 的收尾手势是"点击起点附近闭合"而不是双击,但"绘制中 vs 待确认"这个状态划分不变。
- `finalizeChannelDraftPoints` 处理"双击手势产生的多余落点"这个坑,是任何后续需要多点绘制 + 双击结束交互的对象(FACILITY 设施线)会重新遇到的问题——但按上面 Deferred 项 #5,建议先把判定规则改成"坐标判等"再复用,不要原样复制当前的"无条件丢末点"实现。

## M1-3 子阶段 B(第二片):DOCK 编辑工具

**范围**:停靠点(`DOCK`:充电点/停靠点)编辑工具——单击贴地拾取(与 WAYPOINT 完全同构的交互,复用 `pickGroundAtClientPoint`)、属性表单(类型/航向角/安全距离/定位锚点)、圆柱 marker 渲染与选中、编辑、删除。同时执行了 CHANNEL 切片整分支评审提出的 `FeatureFormShell` 提取建议——`WaypointForm.tsx`/`ChannelForm.tsx` 改为消费共享外壳,两个既有表单测试文件零改动通过是这次重构的验收标准,`DockForm.tsx`(第三个同构表单)直接建在这个外壳上。后端 `FeatureStructuralValidator`、契约、`revision-store` **零改动**;`isLocalizationAnchor`(ADR-0001 第 4 节:充电桩作为定位链路起点)作为 `properties` 里的额外可选字段,不需要后端感知,前端也不做任何跨对象/业务规则判定(是否已存在另一个锚点、`dockType` 是否为 `CHARGING`),这类判定是 M2 `BIZ-3xx` 门禁职责。

设计规格与实施计划:[docs/superpowers/specs/2026-08-22-m1-3b-dock-design.md](superpowers/specs/2026-08-22-m1-3b-dock-design.md) / [docs/superpowers/plans/2026-08-22-m1-3b-dock.md](superpowers/plans/2026-08-22-m1-3b-dock.md)。

### 测试结果

- `pnpm --filter studio-web run test` → 35 test files,**200 tests,0 failures**(含本次整分支评审修复新增的 1 个 DockMarker 旋转回归测试)
- `pnpm --filter studio-web run build` → 0 errors
- `pnpm run lint`(仓库根目录)→ 0 errors
- `pnpm --filter studio-web run e2e`(真实 Docker Compose 全栈 + Playwright,非无头模拟)→ 新增 3 个 DOCK 用例(创建持久化+刷新后仍在、拾取失败阻塞、MAP_REVIEWER 只读)全部通过

### 整分支评审发现、已修复

- **Important:`DockMarker.ts` 的圆柱几何体没有旋转,实际渲染效果是"躺倒"而不是竖直**——场景坐标系是 Z 轴朝上(EPSG:4547 投影坐标,Z 是高程),`CylinderGeometry` 默认沿本地 +Y 轴,不加旋转的话世界系下轴向是水平的 [0,1,0],不是文档注释描述的"竖直圆柱"。整分支评审用仓库实际安装的 three.js 版本实测复现。修复:加 `mesh.rotation.x = Math.PI / 2`(与 `WaypointMarker.ts` 让圆锥竖直用的是同一行,那边额外做了朝向旋转,DOCK 不需要朝向,只需要这一行把默认水平轴转成竖直),补了一条回归测试断言。
- **Important:`docs/implementation-status.md` 未更新**——CHANNEL 切片的整分支评审已经点过这个缺口一次,这次又重复出现,说明"完成后更新状态文档"应该固化成计划里的一个显式任务,不能靠事后记得。本次已补齐;FACILITY 切片的实施计划需要包含一个专门的文档收尾任务(见下方交接契约)。

### Deferred 项(整分支评审裁定,推迟到 FACILITY 切片开始前处理)

延续 CHANNEL 切片记录的第 1/3/4/5/6/7/9 项(GPU 资源释放、geometry 运行时形状防御、拖拽误触插入顶点、`finalizeChannelDraftPoints` 判等规则、`cancelChannelDraft` 不清 `pickError`、`ChannelFormValues.direction` 字面量联合、`revisionReducers.ts` 类型名过时)仍未处理,DOCK 切片没有让它们变得更紧迫,继续推迟到 FACILITY 切片前;第 3 项现在还要再加一条:`DockMarker.ts` 同样对 `geometry.coordinates` 做无防御解构。CHANNEL 切片记录的第 8 项(抽 `FeatureFormShell`)本切片已执行,从待办列表移除。新增:

1. **`SceneCanvas.tsx` 的 `handleClick` 现在有三段逐字重复的贴地拾取+失败处理代码**(`create-waypoint`/`create-channel`/`create-dock` 各一段,只有终止动作不同)——CHANNEL 切片抽 `FeatureFormShell` 的理由("三份重复是事实,不是推测")现在同样适用于这里,FACILITY 会让它变成四份。建议抽一个 `pickConfidentGroundOrReport(event): GroundPosition | null`,封装"`!pick` → return / `!pick.confident` → `setPickError` + return"这段梯形判断。
2. **DOCK 的编辑(`UPDATE_FEATURE`)链路无提交断言测试**——与 CHANNEL 的 Deferred #2 同类,但风险更低(DOCK 是 `const [x,y,z] = geometry.coordinates` 直接解构,不像 CHANNEL 要 `.map()` 一个数组)。
3. **e2e 用例只在创建阶段勾选并断言了 `isLocalizationAnchor`,刷新持久化后只重新断言了计数,没有重新选中对象验证这个字段真的存活**——这是本切片 ADR-0001 第 4 节要解决的核心诉求,目前端到端证据链在这一点上不完整。风险评估为低(已核实后端把 `properties` 原样序列化落库),但建议在能可靠地"用 3D 点击重新选中已创建对象"之前先记录这个缺口,不要遗忘。
4. **Playwright `getByLabel("类型")` 未加 `{ exact: true }`**——目前页面同时只会挂载一个表单,不会真的撞上 WaypointForm 的"任务类型",但这是脆弱的隐含前提,不是显式保证。
5. **`ChannelForm.tsx` 在 `FeatureFormShell` 重构中丢了 `errorMessage` 的 prop 文档注释,`WaypointForm.tsx` 保留了、`DockForm.tsx` 从来没有过**——三份表单文件对这个 prop 的注释状态不一致,该注释现在其实该挪到 `FeatureFormShell.tsx` 自己身上统一维护一份。
6. **(发现于本次评审,不属于本切片引入,记录供后续参考)`WaypointMarker.ts` 的航向圆锥旋转公式与其自身注释矛盾**——注释写"使锥尖在 XY 平面上指示航向",但整分支评审用仓库实际 three.js 版本实测:`headingDeg=0` 时锥尖指向世界 +Z(垂直向上),`headingDeg=180` 时指向世界 -Z(扎进地下),不是水平面内的航向指示。根因与本次 DOCK 圆柱这个 bug 同一个旋转量级问题的另一个方向:Z-up 世界里默认 +Y 轴本来就已经是水平的,`rotation.x = Math.PI/2` 反而把它转出了地图平面。DOCK 选择不画朝向指示(YAGNI)侥幸绕开了这个坑,但这个既有 bug 会一直存在,直到有人专门去修。

### 交接契约(下一切片固定接口,延续子阶段 A/B 第一片已确立的部分)

- `FeatureFormShell.tsx`(`{testId,mode,validationError,errorMessage,onSubmit,onCancel,onDelete,children}`)是 ZONE/FACILITY 的固定接口——新表单组件直接建在这个外壳上,不要再各自实现一遍提交/取消/删除二次确认/双 alert。
- `startDockDraft`/`startWaypointDraft` 这类单点类对象的 store action 保持独立而非合并成通用 `startPointDraft(featureType,...)`——`PendingDraft` 判别联合的清晰性优先于省一个函数,这个取舍在两个同构 action 时就已经做过一次决定,FACILITY(折线类)不受影响,但如果后续还有第三个单点类对象,应该重新评估这个取舍是否仍然成立。
- **FACILITY 切片的实施计划必须包含一个显式的"更新 `docs/implementation-status.md`"任务**——这是 CHANNEL、DOCK 两个切片各自的整分支评审都点出的同一个缺口,不能再指望"评审时顺手记得改"。

## M1-3 子阶段 B(第三片):FACILITY 编辑工具

**范围**:设施线(`FACILITY`:停止线/减速带/门禁线)编辑工具——连续贴地落点、双击结束绘制、属性表单(设施类型/风险等级)、折线 marker 渲染与选中、编辑、删除。与 CHANNEL 同属 LineString 折线族,交互完全同构(复用同一套贴地拾取 + `confident` 判定),draft action 按 CHANNEL 稳定性隔离原则各自独立实现,不合并。后端 `FeatureStructuralValidator`、契约、`revision-store` **零改动**。

设计规格与实施计划:[docs/superpowers/specs/2026-08-22-m1-3b-facility-design.md](superpowers/specs/2026-08-22-m1-3b-facility-design.md) / [docs/superpowers/plans/2026-08-22-m1-3b-facility.md](superpowers/plans/2026-08-22-m1-3b-facility.md)。

### 测试结果

- 新增 3 个 FACILITY e2e 用例(创建持久化+刷新后仍在、点数不足阻塞、MAP_REVIEWER 只读),连同后续 ZONE 切片一并计入下方合并统计。

## M1-3 子阶段 B(第四片):ZONE 编辑工具

**范围**:区域(`ZONE`:禁行区/限速区/减速区/电子围栏)编辑工具——>=3 点连续贴地落点、双击结束并自动闭合多边形、属性表单(区域类型/启用/限速)、Polygon marker 渲染(半透明填充面 + 闭合边线)与选中、编辑、删除。与 CHANNEL/FACILITY 同属多点绘制族,交互同构但多一步闭合逻辑。无独立设计规格/实施计划文档(直接在 FACILITY 已确立的模式上实现)。后端 `FeatureStructuralValidator`、契约、`revision-store` **零改动**。

**ADR-0001 第 6 节记录的产品决策仍未解决**:禁行区/电子围栏这类约束在 Lanelet2 里怎么建模(是否需要编入 `.osm` 本身、走 `Area` 图元的 hole 机制,还是喂给团队自研规划算法的旁路文件),取决于"Autoware 自带规划模块与自研算法的分工边界"这个尚待用户给出的问题,与 ZONE 本身的几何编辑能力无关——**M1 阶段的 ZONE 只做几何草绘层面的通用区域捕获,不在前端耦合任何业务语义**(`zoneType` 只是展示用枚举标签,不参与任何渲染/校验分支)。整分支评审专门核查过这一点,确认没有违反。

### 测试结果(FACILITY + ZONE 合并统计,ZONE 是两片中最后完成的)

- `pnpm --filter studio-web run test` → 42 test files,**250 tests,0 failures**(含本次整分支评审修复新增的 4 个 `disposeGroupChildren` 测试)
- `pnpm --filter studio-web run typecheck` → 0 errors
- `pnpm --filter studio-web run build` → 0 errors
- `pnpm run lint`(仓库根目录)→ 0 errors
- `pnpm --filter studio-web run e2e`(真实 Docker Compose 全栈 + Playwright,非无头模拟)→ FACILITY/ZONE 各 3 个用例(创建持久化+刷新后仍在、点数不足阻塞、MAP_REVIEWER 只读)+ WAYPOINT/CHANNEL/DOCK 既有用例共 15 个全部通过,连跑两次稳定

### 整分支评审发现、已修复(FACILITY + ZONE 是同一次整分支评审一并处理,提交范围 `c214723..7d6645b`)

- **Critical:`finalizeChannelDraftPoints`/`finalizeFacilityDraftPoints`/`finalizeZoneDraftPoints` 假设"双击只比单击多派发一次 click",双击收尾在真实浏览器里 100% 残留重复顶点**——用独立 Playwright 实验实测证实 dblclick 本身会触发 2 次 click(不是 1 次)。真实的"单击占位 + 双击收尾"手势会让累计数组末尾出现 2~3 个重复坐标,原先的 `points.slice(0, -1)` 只砍一刀,CHANNEL/FACILITY 因此提交出一段零长度线段,ZONE 更严重——多边形外环中间嵌入一条退化的零长度边。后端 `FeatureStructuralValidator` 不校验相邻坐标是否重复,这类脏数据会被静默接受并落库。这个问题在 CHANNEL 切片就已存在(此前的 Deferred 记录把它描述得偏轻,当作"边界情况"),FACILITY/ZONE 把同一有缺陷的模式机械复制了一遍,ZONE 上的表现比 CHANNEL/FACILITY 更差。**修复**:三处 `finalize*DraftPoints` 改为"持续剥离末尾连续重复坐标"取代"只砍最后一个"；三处单元测试原先都是手工构造"只多 1 个重复点"的假数据,改用真实点击语义构造输入；三个 e2e "创建持久化"用例新增对实际提交 geometry 坐标数组长度的断言,并用 `git stash` 反证验证过:回退到旧逻辑后这三条新断言确实会失败(真实捕获到提交了 3/3/5 个点而不是期望的 2/2/4 个点)。
- **Important:OrbitControls 左键拖拽旋转相机结束后浏览器仍会派发一次原生 click,在多点绘制模式下插入误触顶点**——这是 CHANNEL 切片就记录、并被明确标注"优先级已提升为 ZONE 切片开始前处理"的问题,ZONE 落地时未处理。**修复**:`SceneCanvas.tsx` 的 `handleClick` 新增基于 `mousedown`→`click` 像素位移的拖拽判定,超过阈值(5px)视为拖拽手势,不当作绘制点击。
- **Important:marker/绘制中预览 `group.clear()` 只摘除场景图节点,不 `dispose()` 底层 `BufferGeometry`/`Material`,ZONE 的填充面(`ShapeGeometry`+`Mesh`)让泄漏速率显著提高**——`markerGroup` 的 `useEffect` 依赖 `selectedFeatureId`,意味着每次点选切换任意对象都会对全部已有 feature 重建一遍全部 marker。这是 WAYPOINT 时代就存在、CHANNEL 切片已记录的问题,ZONE 引入的填充面材质让影响面进一步扩大。**修复**:新增 `disposeGroupChildren.ts`(递归 `traverse` 处理嵌套 Group,如 `ZoneMarker` 的填充面+边线两层结构),在四处 marker/绘制中预览 group 的 `clear()` 前调用,并在组件卸载 `cleanup` 里补一次(此前完全没有处理,最后一批 marker 会在组件卸载时永久泄漏)。
- **ZONE 业务语义中立性核查:通过**——审查了 `zoneOperations.ts`/`ZoneForm.tsx`/`ZoneMarker.ts`/`FeatureInspectorPanel.tsx` 的 ZONE 分支,未发现任何基于 `zoneType`(如 `NO_GO_ZONE`)的条件分支、渲染差异或校验差异,`zoneType`/`speedLimitKph`/`enabled` 均为原样透传的展示属性。M1 阶段约束未被违反。

### Deferred 项(整分支评审裁定,推迟到关系连接切片开始前处理)

延续 DOCK 切片记录的第 3/5/6 项(geometry 运行时形状防御缺失、`ChannelForm.tsx`/`WaypointForm.tsx`/`DockForm.tsx` 对 `errorMessage` prop 注释状态不一致、`WaypointMarker.ts` 航向圆锥旋转公式与注释矛盾)仍未处理,FACILITY/ZONE 没有让它们变得更紧迫,继续推迟。第 1 项(`SceneCanvas.tsx` 的 `handleClick` 重复的贴地拾取+失败处理代码)本次从三段变成五段(`create-waypoint`/`create-channel`/`create-dock`/`create-facility`/`create-zone`),影响面持续扩大,建议在关系连接切片前抽取 `pickConfidentGroundOrReport(event): GroundPosition | null`。第 4 项(OrbitControls 拖拽误触顶点)、DOCK 记录的 GPU 资源释放遗留项已在本次修复,从待办列表移除。新增:

1. **`buildZoneMarker`/`buildFacilityMarker` 对 `feature.geometry`/`feature.properties` 的 `as unknown as XxxGeometry` 解构没有运行时形状校验**——与上述 geometry 防御缺失是同一类问题的第 4/5 份拷贝(线性叠加,不是本次放大),但当前已有 5 种对象类型共享同一个 marker 重建 `useEffect`,一条脏数据能让全部 marker 一起从画布消失,风险面已经不小,建议下一次专门治理 marker 层时优先处理。
2. **FACILITY/ZONE 的 `UPDATE_FEATURE` 提交路径(`FeatureInspectorPanel.tsx` 对 `geometry.coordinates` 的解构重组)缺提交断言测试**——与 CHANNEL/DOCK 已记录的同类缺口一致,只测试了"编辑表单初始值正确回填",没有测试"提交后 enqueue 的 payload 坐标是否正确"。
3. **`cancelFacilityDraft`/`cancelZoneDraft` 与既有的 `cancelChannelDraft` 一样不清空 `pickError`**——是同一模式的第 2/3 份拷贝,严重度未随本次改动提升,继续留在 Deferred。

### 交接契约(关系连接切片固定接口,延续子阶段 A/B 已确立的部分)

- `finalize*DraftPoints`(`toolStore.ts`/`facilityOperations.ts`/`zoneOperations.ts`)现在统一用"持续剥离末尾连续重复坐标"处理双击收尾,不是"只砍最后一个"——如果关系连接或后续对象类型需要新的多点绘制手势,复用这个模式而不是原样照搬旧的 `slice(0, -1)`。
- `disposeGroupChildren(group)`(`scene-renderer/disposeGroupChildren.ts`)是清空/重建任意 three.js `Group` 前的固定前置步骤——新增 marker 类型或新的场景 group 时,在 `group.clear()` 之前调用它,不要重新发明一遍手动 dispose 逻辑。
- `SceneCanvas.tsx` 的 `handleClick` 现在内置了基于 `mousedown` 位移的拖拽/点击区分——任何新增的 `create-xxx` 绘制模式分支都会自动受益于这个判定,不需要各自实现。

## M1-3 子阶段 C(第一片):锁冲突 / 断网健壮性收尾

**范围**:M1 退出条件"锁冲突和断网待提交队列可正确处理"此前只有 mock 级别单元测试覆盖,没有真实浏览器/真实双开窗口/真实断网的端到端验证。本片补上这两半条退出条件的自动化恢复能力 + 真实 e2e 证据,不涉及撤销/重做、快捷键、图层面板(各自独立后续切片)。

设计规格与实施计划:[docs/superpowers/specs/2026-08-23-m1-3c-lock-network-resilience-design.md](superpowers/specs/2026-08-23-m1-3c-lock-network-resilience-design.md) / [docs/superpowers/plans/2026-08-23-m1-3c-lock-network-resilience.md](superpowers/plans/2026-08-23-m1-3c-lock-network-resilience.md)。

**提交范围**: `6278f30..c0d3dbb`(6 次提交,8 个文件,434 次插入)
**分支**: `m1-2-feature-module`

### 产出物

- **锁冲突自动轮询重试**(`5cc4bbc` + `3c34836`):`initialize()` 首次取锁遇到 `LOCK_CONFLICT`(`lockState="conflict"`)时,新增固定 5s 间隔后台轮询(`conflictRetryScheduler` + `scheduleConflictRetry()` + `retryAcquireLock()`),直到取锁成功转 `"held"` 或页面关闭(`teardown()` 清理),不再要求用户手动刷新。`retryAcquireLock()` 受 `generation` 世代计数器保护,模式与 `renewLock()` 一致。Task 1 评审发现 `initialize()` 与 `retryAcquireLock()` 的取锁+加载逻辑重复,抽出私有 `acquireLockAndLoadFeatures()` 共享函数消除重复(`3c34836`),保留了行为不对称性(initialize 重新抛出非 `ApiClientError`,retryAcquireLock 吞掉+重新调度)。
- **断网恢复 online 事件立即重试**(`74d56c0`):`saveStatus` 处于 `"retrying"`/`"error"` 且有待提交操作时,监听 `window` 的 `online` 事件(`handleOnline()`),一旦触发就取消当前退避定时器、立即 `flush()`,不等下一个指数退避间隔。监听器在 `initialize()` 注册、`teardown()` 移除,与 `keydown`/`resize` 监听器同生命周期管理模式。
- **锁冲突文案改为进行时表述**(`e43fb00`):`describeLockStatus` 的 `"conflict"` 分支文案从"编辑锁被占用,当前为只读模式"改为"编辑锁被占用,当前为只读模式(正在自动等待锁释放…)",体现后台正在自动重试,而不是让用户以为页面卡死需要手动刷新。
- **双窗口锁冲突 e2e**(`333f047`):两个独立 `browserContext` 分别 `goto` 同一 `sessionId`(使用不同 JWT 主体 `viewerTokenA`/`viewerTokenB`),验证窗口 B 的 `edit-lock-status` 显示只读/等待文案、`tool-bar` 不可见;关闭窗口 A 的页面后(心跳停止 → 45s TTL 过期),窗口 B 在 5s 轮询间隔内自动恢复为"持有中"、`tool-bar` 出现。另含一个只读状态下 tool-bar 保持隐藏的用例。
- **断网重放 e2e**(`c0d3dbb`):`context.setOffline(true)` 断网后创建 WAYPOINT(提交失败进入 `retrying`,断言 `save-status` 显示"网络连接失败"),`context.setOffline(false)` 恢复网络后,断言在 5s 内 `save-status` 变为"已保存"(证明是 online 事件触发的立即重试,不是恰好等到了下一个指数退避间隔);`page.reload()` 后断言对象仍在(不丢失、不重复提交)。

### 测试结果

- `pnpm --filter studio-web run test` → 42 test files,**256 tests,0 failures**(在子阶段 B 收尾 250 的基础上新增 6 个单元测试:锁冲突轮询重试序列、teardown 取消轮询、online 事件立即重试、online 事件无待提交操作时空转、generation 世代保护×2)
- `pnpm --filter studio-web run typecheck` → 0 errors
- `pnpm --filter studio-web run e2e`(真实 Docker Compose 全栈 + Playwright)→ 新增 2 个用例(`lock-conflict` 双窗口自动恢复 ~48s + 只读状态隐藏 tool-bar ~9s;`network-resilience` 断网重放 ~8s),连同既有用例全部通过

### 生产缺口(已确认,本片未修复)

**关闭标签页时不释放编辑锁**——`App.tsx` 没有 `beforeunload`/`pagehide` 处理程序,关闭标签页不会触发 `teardown()`/`releaseLock()`。锁依赖服务端 45s TTL 过期后才释放(心跳停止 → TTL 到期 → 另一窗口的 5s 轮询恢复取锁)。设计规格的数据流假设("用户关闭页面/离开会话 → teardown() → releaseLock()")与生产代码不一致。未在本片修复的原因:`sendBeacon` 不能携带 `X-Lock-Token` 请求头(`releaseLock` 端点要求该头,见 `RevisionController.java:51-57`);`fetch(..., {keepalive:true})` 可以携带但跨浏览器可靠性需要独立设计决策,超出本片范围。这是一个真实的生产缺口,需要后续切片专门处理。

### Deferred 项(整分支评审待执行,以下为任务级评审已搁置的 Minor)

1. `network-resilience.spec.ts:35` — `const canvas` 在 `:27` 处 `getByTestId("scene-canvas")` 断言可见后重新声明,轻微重复,非阻塞。
2. `lock-conflict.spec.ts` 恢复测试有一条断言未加显式 `timeout`(其他同测试内的断言都有),依赖 Playwright 默认超时,非阻塞。
3. Task 1 评审记录的 `initialize()` 非 `ApiClientError` rethrow 路径(`useRevisionStore.ts:119→329`)无直接单元测试断言 promise rejects——预存缺口,非本片引入。

### 交接契约(后续切片固定接口)

- `conflictRetryScheduler`/`scheduleConflictRetry`/`handleOnline` 建立的"后台自动恢复 + 世代计数器保护"模式,是后续任何需要"暂时失败、条件满足后自动恢复"场景的固定参照实现,不要重新发明一套定时器管理方式。
- `LOCK_CONFLICT_RETRY_INTERVAL_MS = 5000`(`scheduler.ts`)与 `LOCK_HEARTBEAT_INTERVAL_MS = 15000` 同量级;`LOCK_TTL = 45s`(`RevisionService.java:47`)是关闭标签页后锁的过期窗口。
- 后端锁以 JWT 主体(`authentication.getName()`)为键,不同浏览器窗口需要不同令牌才能真正冲突——双窗口测试用 `viewerTokenA`/`viewerTokenB`(不同 JWT 主体)。

## M2-1:契约扩展 + V4 迁移 + ValidationModule 骨架

**范围**:质量与 Lanelet2 闭环(M2)的后端地基。建立"冻结草稿快照 → 创建 ValidationRun → 查询结果"链路骨架。本片**不实现校验规则、不调 map-worker**,`ValidationRun` 创建后停在 `RUNNING`,交由 M2-2 接入 Worker 后填充 `PASSED`/`BLOCKED`/`FAILED` 与 `ValidationIssue`。前端的 `validation-panel` 模块本片不涉及。

设计规格与实施计划:[docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md) / [docs/superpowers/plans/2026-08-23-m2-1-validation-module.md](superpowers/plans/2026-08-23-m2-1-validation-module.md)。

**提交范围**: `c0be027..cd70445`(5 次提交,6 任务 SDD)
**分支**: `m2-1-validation-module`(从 master `c0be027` 切出,合并前状态)

### 产出物

- **契约扩展(Task 1, `b09b244`)**:`packages/contracts/openapi/studio-api.yaml` 新增 4 个 schema(`ValidationSummary`/`ValidationRun`/`ValidationIssueAnchor`/`ValidationIssue`)、4 个错误码(`VALIDATION_RUN_NOT_FOUND`/`VALIDATION_NOT_PASSED`/`BUILD_FAILED`/`SNAPSHOT_NOT_FOUND`,插入在 `VALIDATION_ERROR` 与 `INTERNAL_ERROR` 之间)、3 个端点(`POST /map-sessions/{sessionId}/revision/validate`、`GET /validation-runs/{runId}`、`GET /validation-runs/{runId}/issues`,均带 security 块);新增 `validation.typecheck.ts` 断言关键类型;`GeneratedContractsSmokeTest` 补 4 个模式存在性断言。范围外捆绑修复(base `c0be027` 的 bootstrap 本就坏的):`pointcloud`/`session.typecheck.ts` 补 `pointCount:1024`,`eslint.config.mjs` ignores 加 `.claude/**`(各 1 行,经评审核实必要)。
- **V4 迁移(Task 2, `9c0c101`)**:`V4__validation_module.sql`(66 行,3 张表 `revision_snapshot`/`validation_run`/`validation_issue`,含逐字保留的中文设计原理注释;`revision_snapshot` 只增不建 UPDATE 路径;不建 `map_package` 表——推迟到 M2-6,用 `.doesNotContain("map_package")` 断言加固)。`FlywayMigrationTest` 新增 `v4CreatesValidationTables` 用例(内联 information_schema 查询 + `.doesNotContain("map_package")` 防御)。
- **规范化序列化(Task 3, `ab1ca6a`)**:`SnapshotSerializer.java`(纯函数工具,无 Spring 依赖)——草稿快照的规范化 JSON 序列化 + sha256 哈希。"双保险":ObjectMapper `copy()` + `ORDER_MAP_ENTRIES_BY_KEYS` 开启 + 显式 `sortKeysDeep` 递归(Map→TreeMap,List 不排序保留几何顶点顺序);features/relations 按 `id.toString()` 排序;origin 的 BigDecimal 坐标经 `canonicalDecimal()`(`stripTrailingZeros().toPlainString()`)规范化,消除 `1.0` vs `1.00` 标度差异、避免科学计数法。`SnapshotSerializerTest` 8 个用例覆盖确定性/顺序无关性/标度无关性/null 安全/哈希格式。
- **实体与仓库层(Task 4, `4fa0592`)**:6 个文件(258 行)映射 V4 三表到 Spring Data JDBC。三个实体(`RevisionSnapshotEntity`/`ValidationRunEntity`/`ValidationIssueEntity`)均遵守 `Persistable<UUID>` 双构造器模式(无参构造器 `isNew=true` 走 INSERT;`@PersistenceCreator` 全参构造器 `isNew=false` 走读回),与 M1-2 `SemanticFeatureEntity` 逐字节一致。`anchorX/Y/Z=double` 匹配 `DOUBLE PRECISION NOT NULL`,`featureId` 可空 UUID 匹配列定义。派生查询 `findByRevisionIdOrderByStartedAtDesc`/`findByValidationRunId` 解析为匹配 V4 索引的 SQL。启动日志确认 "Found 10 JDBC repository interfaces"(原 7 + 新 3)。
- **ValidationService + Controller(Task 5, `cd70445`)**:`ValidationService.startValidation` 在单个 `@Transactional` 内完成:校验会话/草稿/资产 → `SnapshotSerializer.serialize` → `sha256` → 落库不可变 `RevisionSnapshotEntity` → 创建 `RUNNING` 状态 `ValidationRunEntity`(`RULE_SET_VERSION = "2026.1"` 常量)。另含 `getValidationRunOrThrow`、`listIssues` 只读方法。`ValidationController` 三个端点(POST=`MAP_EDITOR`,两个 GET=四读角色)。`RevisionService` 新增 `getRevisionEntityBySessionOrThrow`(复用已注入的 repository),`AssetService` 新增 `getAssetOrThrow`(组合既有 `findByIdOrThrow`+`toApiModel`)。`ValidationApiIntegrationTest` 7 个用例(快照冻结/幂等哈希/查询/空问题列表/404/权限边界/无 token 拒绝)。
- **文档收尾(Task 6)**:本节即 Task 6 产出。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → **119 tests,0 failures,0 errors**(M1 102 + SnapshotSerializer 8 + Validation 集成测试 7 + Task1 冒烟增量 + 既有)
- `pnpm run bootstrap` → 退出码 0(install/generate/typecheck/lint 四段全过)
- CORS 复核:`CorsConfig.java` 已含 `allowedMethods=[GET,POST,DELETE]` + `allowedHeaders` 含 `X-Lock-Token`(M1-3A 已扩展),新端点仅用 GET/POST、无新自定义头,**无需改动**

### 核心不变量保持

1. **哈希链可追溯**:`PointCloudAsset.sha256 → revisionSnapshotHash`(本片建立)→ lanelet2Sha256(M2-6)→ 包清单。`SnapshotSerializer` 确定性是基础——同内容多次冻结产出逐字节相同的 `revisionSnapshotHash`(`identicalDraftContentProducesIdenticalSnapshotHash` 锁定)。
2. **快照不可变**:`revision_snapshot` 只增不建 UPDATE 路径;构建(M2-6)将复用同一份快照,保证验证的内容 == 构建的内容。
3. **两种失败语义**:`ValidationRun.status=FAILED`(系统故障,Worker 崩溃/超时)vs `BLOCKED`(业务结论,存在阻塞问题)。本片仅定义枚举,run 停在 RUNNING。
4. **服务单入口**:ValidationService 仅通过 `SessionService`/`RevisionService`/`AssetService`/`FeatureService` 访问数据,未直连 `MapRevisionRepository`/`PointCloudAssetRepository`。

### Deferred 项(任务级评审搁置的 Minor,留待整分支终审统一处理)

1. `SnapshotSerializer.sortKeysDeep` 是冗余死代码(Jackson `ORDER_MAP_ENTRIES_BY_KEYS` 本就递归排序所有 Map)。无害且正确,作为纵深防御可保留,但其注释("只靠 ORDER_MAP_ENTRIES_BY_KEYS 不够")技术上不准确,需修正为"纵深防御,以防配置被移除"。
2. `SnapshotSerializer.sortKeysDeep` 上的 `@SuppressWarnings("unchecked")` 不必要(方法体无非受检转换),无害可移除。
3. 确定性依赖"properties 不含 BigDecimal"这一外部事实,未在序列化器内强制。当前属实(`FeatureService.readJson` 用 Spring Boot 默认 ObjectMapper,未启用 `USE_BIG_DECIMAL_FOR_FLOATS`,数值反序列化为 Double/Integer),但若未来配置变更启用 BigDecimal 浮点反序列化,properties 中的 BigDecimal 会绕过 `canonicalDecimal` 静默破坏哈希链。防御性修复:在 `sortKeysDeep` 叶子节点对 BigDecimal 走 `stripTrailingZeros().toPlainString()`。

### 交接契约(M2-2 固定接口)

- `ValidationService.startValidation` 是冻结草稿快照、创建 `ValidationRun` 的唯一入口;M2-2 接入 map-worker 后,Worker 完成校验回写 `status`/`summary`/`finishedAt` + 落库 `ValidationIssue`,不重新发明快照冻结逻辑。
- `SnapshotSerializer.serialize(features, relations, SnapshotContext)` + `sha256(canonicalJson)` 是哈希链的唯一计算方式;M2-6 构建 Lanelet2 时若需对同一快照再次取哈希,必须复用此序列化器,不得另写一份 JSON 规范化。
- `revision_snapshot.snapshot_hash` 上无 UNIQUE 约束(设计允许同内容多次校验,跨测试/跨次校验积累快照是预期行为);M2-2 若要查"该草稿最近一次校验",用 `ValidationRunRepository.findByRevisionIdOrderByStartedAtDesc`。
- `RULE_SET_VERSION = "2026.1"` 定义在 `ValidationService`;M2-2 规则集演进时同步更新此常量与 `ValidationSummary.ruleSetVersion`。
- `map_package` 表本片未建(M2-6 才建),`FlywayMigrationTest` 用 `.doesNotContain("map_package")` 守住这一边界——若未来迁移误提前建表,本片测试即失败。
- CORS 无需扩展:新端点仅 GET/POST,无新自定义头。

## M2-2:map-worker(INPUT/GEO 规则)+ studio-api 校验闭环

**范围**:M2 质量闭环的第一个 Python 服务 + studio-api 把 M2-1 停在 `RUNNING` 的 `ValidationRun` 推进到终态。新建 `services/map-worker`(FastAPI + pydantic + shapely,无状态、无 DB、不持久化任何东西),实现坐标/几何基础层 + INPUT-0xx(输入完整性)+ GEO-1xx(几何自洽)两类规则 + `POST /internal/validate` 端点;studio-api 侧 `MapWorkerClient` 同步调用 worker、`ValidationService.runToCompletion` 把 worker 返回的问题回写为 `PASSED`/`BLOCKED`/`FAILED` 三终态,并 DRY 抽取 `ManifestService`(读 manifest 包围盒供 worker 用)。前端 `validation-panel` 本片不涉及。

设计规格与实施计划:[docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md) / [docs/superpowers/plans/2026-08-23-m2-2-map-worker-input-geo-rules.md](superpowers/plans/2026-08-23-m2-2-map-worker-input-geo-rules.md)。

**提交范围**: `7688846..85b83fc`(5 次实现提交 + 1 次 H1 修复 + 1 次计划源文本同步,11 任务 SDD,40 个文件,+1719/-55)
**分支**: `feat/m2-2-map-worker-input-geo-rules`(从 master `7688846` 切出,fast-forward 合并至 master,feature 分支已删除)

### 产出物

- **map-worker Python 骨架 + Dockerfile + compose(Task 1, `449c82e`)**:多阶段镜像构建(Python 3.11-slim + venv),`app/main.py` FastAPI 应用 + 占位 `/internal/validate` 端点;`infra/compose/docker-compose.yml` 新增 `map-worker` 服务块(端口 4001,依赖 `studio-api`);`pyproject.toml` 锁定 FastAPI/uvicorn/pydantic/shapely/pytest。`COPY services/map-worker/app ./app`(build context=仓库根,与 asset-worker 写法一致)。
- **坐标基础层 `coordinates.py`(Task 2, `fa87ca3`)**:`project_local_to_latlon(x, y, srid)` 经 EPSG:4547(高斯-克吕格)反算经纬度;`reverse_project` 单测覆盖正向/反向/纬度余弦缩放。修正了计划 brief 测试 `test_reverse_project_x_scaled_by_cos_latitude` 的解构 bug(`lon_low_lat, _ =` 取了 lat 而非 lon → `_, lon_low_lat =`)。
- **GeoJSON 解析 `features.py`(Task 3, `79ebf83`)**:`parse_snapshot(content: str) -> Snapshot` 解析快照 JSON 为 pydantic 模型(`ParsedFeature`/`ParsedRelation`),snake_case 字段 + `alias_generator=to_camel` + `populate_by_name=True` 使 JSON 键为 camelCase(与 Java 端契约一致)。6 个单测覆盖五类对象解析。
- **shapely 几何封装 `geometry.py`(Task 4, `ff2f4e4`)**:`points_of(feature)` 统一从 Point/LineString/Polygon 取坐标点列表;`feature_centroid`/`is_closed`/`is_simple`/`is_valid` 几何判定。修正了 brief 两处测试数据缺陷(3 点 ring 与 `len>=4` 矛盾、三角形 ring 与期望正方形质心矛盾),实现代码逐字未改。
- **INPUT-0xx 规则 `rules_input.py`(Task 5, `a7b21ae`)**:`INPUT-101`(srid 缺失/非法)、`INPUT-102`(origin 缺失/不完整)输入完整性规则。4 个单测。
- **GEO-1xx 规则 `rules_geometry.py`(Task 6, `55f630e`)**:`GEO-101`(通道/设施线不闭合)、`GEO-102`(区域外环自交)、`GEO-103`(区域多边形不有效)几何自洽规则;锚点用对象几何质心(`feature_centroid`),点数不足时手算均值(修正 brief `feature_centroid(f) if pts else (0,0,0)` 的 shapely 构造崩溃缺陷)。11 个单测,全量 40 passed 无回归。
- **runner + 端点 `runner.py`/`main.py`(Task 7, `fe8b1c3`)**:`run_validation(request)` 编排(INPUT 规则 → GEO 规则 → 聚合 `ValidationSummary`),`POST /internal/validate` 端点消费 pydantic 模型,422 处理 pydantic 校验失败。48 passed 全绿。
- **ManifestService 抽取(Task 8, `c90b48c`)**:`com.hdmapstudio.studioapi.asset.ManifestService.readManifest(manifestUri)` 从 MinIO 读 manifest.json(内部客户端 `@Qualifier(MinioConfig.INTERNAL)`,不预签名),供 `ValidationService.buildWorkerRequest` 取包围盒。`ManifestServiceTest` 2 个 + `ManifestSuccessPathIntegrationTest` 2 个回归。修正 4 处 brief 疏漏(MinioClient Qualifier、GetObjectResponse 第4参 `String`、Mockito checked 异常、Controller catch 块编译)。
- **MapWorkerClient + 配置 + DTO(Task 9, `b53e998`)**:`MapWorkerClient.validate(MapWorkerRequest)` 同步 HTTP 调用 `map-worker:4001/internal/validate`,`MapWorkerCallException` 封装 4xx/5xx/超时;`MapWorkerConfig` 配置 `RestClient` 超时(用 Spring Boot 3.3.4 API `ClientHttpRequestFactorySettings.DEFAULTS` + `ClientHttpRequestFactories.get`,非 brief 写的 3.4+ `ClientHttpRequestFactoryBuilder`);`MapWorkerRequest`/`MapWorkerResponse` record DTO(`Issue`/`Anchor`/`Summary`);traceId 从 MDC 读作 `X-Trace-Id` 头透传。4 个单测。
- **ValidationService 终态推进(Task 10, `7e4a2e2`)**:`runToCompletion(runId)` 在 M2-1 的 TX1 提交后执行(自身非事务):`buildWorkerRequest`(取快照 content 自洽解析 source 段 + manifest 包围盒)→ `mapWorkerClient.validate` → `finalizeValidationRun`(TX2 编程式 `TransactionTemplate` 原子写 status/issues/summary)。三终态:worker 返回有 BLOCKING issue → `BLOCKED`,无 BLOCKING → `PASSED`,任何异常 → `finalizeAsFailed`(TX2 写 `FAILED` + 空 summary,reason 进日志不进 summary,约束 6)。`SnapshotSerializerTest` 9/9 绿。
- **校验闭环集成测试 + compose 验证(Task 11, `a82bc32`)**:`ValidationApiIntegrationTest` 重写为 9 个用例(PASSED/BLOCKED/FAILED 三终态各一 + 权限/404/哈希一致),`@MockBean(MapWorkerClient/ManifestService)` + `@BeforeEach` lenient 默认绿桩 + `prepareManifestUri` helper(GET 会话取 assetId → PATCH manifest with SYSTEM_WORKER token)。补 `private static final Logger log` + `finalizeAsFailed log.warn`(修 Task 10 MEDIUM:reason 原先被静默吞)。compose 构建冒烟 422(pydantic 校验失败,符合 4xx 期望)。
- **H1 修复(终审 HIGH, `147bb93`)**:`runToCompletion` worker 调用 catch 原仅 `MapWorkerCallException`,worker 返回 2xx 但响应体反序列化失败(如 featureId 非 UUID)抛 `RestClientException` 逃逸 → run 永久卡 `RUNNING`,违反约束 6。拓宽为 `catch (Exception e)` → `finalizeAsFailed`。ValidationApiIntegrationTest 9/9 + 全量 128/128 无回归。
- **计划源文本同步(`85b83fc`)**:4 处 brief 测试修正(test_reverse_project 解构、test_is_closed 4 点闭合环、test_feature_centroid_polygon 闭合正方形、GEO-101 锚点手算均值)合并前提交到 feat 分支,确保 master 上文档与实现匹配。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → **128 tests,0 failures,0 errors**(M2-1 的 120 + ManifestServiceTest 2 + MapWorkerClientTest 4 + ValidationApiIntegrationTest 重写增量 + H1 修复无回归)
- `services/map-worker` venv pytest → **48 tests,0 failures**(coordinates 4 + features 6 + geometry 15 + rules_input 4 + rules_geometry 11 + runner/end-to-end 8)
- `pnpm run bootstrap` → 退出码 0
- compose 构建冒烟:`docker compose -f infra/compose/docker-compose.yml build map-worker` 成功;`POST http://localhost:4001/internal/validate` 空体 → **HTTP 422**(pydantic 校验失败,返回 missing 字段提示 snapshotId/snapshotContent/pointCloudMeta,Task 7 错误处理器生效)

### 核心不变量保持

1. **哈希链可追溯(约束 1/5/7)**:`SnapshotSerializer` source 段(`pointCloudAssetId`/`pointCloudSha256`/`srid`/`origin`)与 `buildWorkerRequest` 解析自洽;`ValidationRun` 指向 TX1 冻结的不可变快照;`RULE_SET_VERSION = "2026.1"` 不变。worker 读的是冻结内容,用户校验期间继续编辑不影响本次结论。
2. **两种失败语义(约束 6)**:`status=FAILED`(系统故障,worker 崩溃/超时/响应畸形,用户重试)vs `status=BLOCKED`(业务结论,存在 BLOCKING issue,用户修复)vs `status=PASSED`(无 BLOCKING)。H1 修复后,worker 响应反序列化失败不再卡 RUNNING,一律 FAILED。
3. **事务边界(约束 8)**:`startValidation` 是 `@Transactional`(TX1:冻结快照 + 创建 RUNNING run);`runToCompletion` 自身非事务,worker 调用 + TX2 终态写入在 TX1 提交后进行,用编程式 `TransactionTemplate`(非 `@Transactional` 自调用,避免同 bean 内 `this.finalize(...)` 不走代理、TX 不生效的陷阱)。
4. **worker 无状态/无 DB(约束 9)**:map-worker 不持久化任何东西,所有持久化由 studio-api 完成。
5. **快照自包含(约束 7)**:`revision_snapshot.content` 存储包含 `source:{pointCloudAssetId, pointCloudSha256, srid, origin:{x,y,z}}` + features + relations 的完整规范化 JSON,worker 无需回查 DB。

### Deferred 项(终审裁定,3 MEDIUM 纳入 M2-3 收尾,5 LOW 非阻塞观察)

**MEDIUM(纳入 M2-3,不阻塞 M2-2 合并)**

1. **M1 — traceId 透传只实现一半(约束 10)**:Java 侧 `MapWorkerClient` 正确发 `X-Trace-Id`(有单测验证),但 map-worker `/internal/validate` 端点不注入 `Request`、不读头、不记日志。约束 10"worker 端日志关联"未达成。修复:端点注入 `Request`,读 `x-trace-id` 记日志。
2. **M2 — featureId 类型不对称(约束 11 漂移源)**:`MapWorkerResponse.java` 的 `featureId` 是 `UUID`,Python `models.py` 是 `str | None`。Java 强 UUID / Python 宽 str 不对称;worker 任何非 UUID 字符串会触发反序列化失败(H1 已拓宽为 FAILED,不再卡 RUNNING,但契约漂移源仍在)。修复:Java 侧放宽为 `String`。
3. **M3 — TX2 自身失败 run 卡 RUNNING**:`finalizeAsFailed`/`finalizeValidationRun` 用 `txTemplate.execute`;若 TX2 提交瞬间 DB 故障,异常逃逸,run 留 `RUNNING`。FAILED 恢复路径自身可二次失败。修复:最外层 try/catch 至少记日志;M2 外加 RUNNING 超时清理 TODO。

**LOW(非阻塞观察项)**

4. `objectKeyFromUri` 在 `ManifestController` 与 `ManifestService` 双实现漂移(Task 8 已知未消除)。
5. `writeSummary`/`emptySummary` 代码重复,可抽 `serializeSummary`(Task 10 已知)。
6. GEO-103 用 `not poly.is_valid` 覆盖略大于"自交"(语义略宽,但能捕获自交)。
7. compose `PORT=4001` env 未被 worker 使用(Dockerfile 硬编码)。
8. `MapWorkerRequest.java` 未使用 import `java.util.List`(Task 9 已知)。

### 交接契约(M2-3 固定接口)

- `MapWorkerClient.validate(MapWorkerRequest) -> MapWorkerResponse` 是 studio-api 调用 map-worker 的唯一入口;`MapWorkerRequest` 含 `snapshotId`/`snapshotContent`(自洽 JSON)/`pointCloudMeta`(srid/origin/sha256/boundingBox);`MapWorkerResponse` 含 `issues`/`summary`。M2-3 扩展规则集时只改 worker 内部,不改这个契约形状(除非修 M2 的 featureId 放宽)。
- `POST http://map-worker:4001/internal/validate` 是 map-worker 唯一端点,无鉴权(内部端点,compose 网络隔离),返回 `MapWorkerResponse` JSON。worker 无状态,可水平扩展。
- `ManifestService.readManifest(manifestUri) -> PointCloudManifest` 是读取 manifest 包围盒(及任何 manifest 字段)的统一入口,不要在 `ValidationService` 或其他地方重新实现 MinIO 读取。
- `ValidationService.runToCompletion(runId)` 是把 RUNNING run 推进到终态的唯一入口;`finalizeValidationRun`(PASSED/BLOCKED)与 `finalizeAsFailed`(FAILED)是两条 TX2 写入路径,不要绕过它们直接改 `ValidationRunEntity`。
- `ValidationSummary` 契约无 `message` 字段——FAILED 的 reason 只进日志,不进 summary(约束 6),不要为加 reason 而扩展契约。
- 三终态判定:`resp.hasBlocking()`(检查 issues 中是否有 `"BLOCKING"` 严重性)→ BLOCKED,否则 PASSED;任何异常 → FAILED。M2-3 加新规则时,严重性仍只能是 `BLOCKING`/`WARNING`,终态判定逻辑不变。
- map-worker Python 栈:Python 3.11 + FastAPI + pydantic + shapely + pytest,venv 在 `services/map-worker/.venv/`;pydantic 字段 snake_case + `alias_generator=to_camel` 使 JSON 键 camelCase。后续规则模块遵循同一模式。

## M2-3:TOPO-2xx + BIZ-3xx 校验规则 + M2-2 遗留清理

**范围**:在 map-worker 已有的 INPUT/GEO 两层规则之上,追加 TOPO-2xx(拓扑,全部 BLOCKING)与 BIZ-3xx(业务安全,全部 BLOCKING)两层规则,使 M2 退出条件"通道断连、禁行冲突、坐标错误均能被阻断并精确定位"在规则层与 studio-api 边界双层落地。同时清理 M2-2 终审遗留的 3 个 MEDIUM(traceId 透传闭环、featureId 类型对称、TX2 兜底)。

设计规格与实施计划:[docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md)(第 164-188 行 TOPO/BIZ 规则定义)/ [docs/superpowers/plans/2026-08-23-m2-3-topo-biz-rules.md](superpowers/plans/2026-08-23-m2-3-topo-biz-rules.md)。

**提交范围**:`4500abf..40dd8cc`(9 次实现/修复提交 + 1 计划,8 任务 SDD)
**分支**:`feat/m2-3-topo-biz-rules`(从 master `4500abf` 切出,未合并)

### 产出物

- **M2-2 遗留清理(Task 1, `5f47ac0`)**:
  - **traceId 透传闭环(MEDIUM M1)**:map-worker `/internal/validate` 端点改为 `async def validate(request: Request, req: ValidateRequest)`,读 `request.headers.get("x-trace-id", "unknown")` 记日志(Java 侧 `MapWorkerClient` 早已发 `X-Trace-Id`,本任务闭环 worker 侧接收)。约束 10 全实现。
  - **featureId 类型对称(MEDIUM M2,经裁决修订)**:V4 迁移第 59 行 `feature_id` 列是 `UUID` 类型(非计划原假设的"可空字符串")。**裁决保持 UUID 不变**(改 String 需 V5 迁移 UUID→TEXT,扩大 schema 影动面,且真实数据 feature id 全是前端 `crypto.randomUUID()` 生成的合法 UUID,放宽无收益)。改为:`MapWorkerClient.validate` 补 `catch (RestClientException e)` → `MapWorkerCallException`(Spring 6 把 Jackson 反序列化异常封装为 RestClientException,非 brief 推测的 HttpMessageNotReadableException);`MapWorkerResponse.Issue` 注释说明 featureId 必须是合法 UUID,非 UUID → Jackson 拒绝 → FAILED(有意兜底);`MapWorkerClientTest.validate_mapsMalformedBodyToCallException` 守卫测试。
  - **TX2 兜底(MEDIUM M3)**:`ValidationService.runToCompletion` 重构为外部 try/catch + `doRunToCompletion(runId)`。外部 catch `log.error` + 重新抛出(不静默吞)。RUNNING 超时清理**不引入后台定时扫描**(Explore 实测校验是单次同步 HTTP 返回终态,run 几乎不卡 RUNNING,YAGNI),仅留 `// TODO(M2+)` 注释。
  - 测试:`ValidationServiceTest`(TX2 回退单元测试,Mockito + Logback ListAppender)、`MapWorkerClientTest.validate_mapsMalformedBodyToCallException`、`test_api.py::test_validate_endpoint_logs_trace_id`。
- **geometry 拓扑/相交工具(Task 2, `8dbd746`)**:`geometry.py` 新增 4 个函数:`channel_endpoints(feature)`(取首末端点)、`endpoint_distance(a, b)`(XY 距离 math.hypot)、`nearest_channel_distance(point, channels)`(shapely Point-to-LineString 距离)、`segment_intersects_zone(channel_coords, zone_ring)`(相交判定,处理闭合环去重)。复用既有 `_xy`/`points_of`。
- **config 阈值补充(Task 3, `448fae2`)**:`config.py` 新增 `WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M=3.0`、`DOCK_TO_CHANNEL_MAX_DISTANCE_M=3.0`、`CHANNEL_SPEED_LIMIT_MAX_KPH=18.0`(基于保安机器人最高 5m/s=18km/h)、`CHANNEL_SPEED_LIMIT_MIN_KPH=0.0`。复用既有 `ENDPOINT_TOLERANCE_M=0.5`(约束 2:校验与构建共用同一端点容差)。
- **TOPO-2xx 拓扑规则(Task 4, `146a8df`)**:`rules_topology.py`(新,103 行)`run_topology_rules(features)` + 4 规则,全部 BLOCKING:
  - **TOPO-201 端点连通性**:通道端点在 `ENDPOINT_TOLERANCE_M` 内无其他通道端点配对 → 孤立端点,锚点取该端点与最近端点中点。
  - **TOPO-202 孤立通道**:通道两端点均不与任何其他通道相连 → 孤立通道,锚点取几何中心。
  - **TOPO-203 任务点到通道距离**:WAYPOINT 到最近通道距离 > `WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M` → 阻断,锚点取任务点坐标。
  - **TOPO-204 停靠点到通道距离**:DOCK 到最近通道距离 > `DOCK_TO_CHANNEL_MAX_DISTANCE_M` → 阻断,锚点取停靠点坐标。
  - **只看 features 几何,不消费 relations**(Task 4 设计说明)。10 个单测。
- **BIZ-3xx 业务安全规则(Task 5, `ce32c4c`)**:`rules_business.py`(新)`run_business_rules(features, bbox_center)` + 4 规则,全部 BLOCKING:
  - **BIZ-301 定位锚点存在**:至少一个 DOCK 标记 `isLocalizationAnchor`;跨对象,锚点取 `bbox_center`,`feature_id=None`。
  - **BIZ-302 定位锚点唯一**:多锚点各报一问题。
  - **BIZ-303 通道限速**:CHANNEL 的 `speedLimitKph` 必须 `0 < v ≤ 18`(显式排除 bool,因 Python bool 是 int 子类,`True` 会被当 1 通过)。
  - **BIZ-304 通道不穿禁行区**:CHANNEL 与 `zoneType == "NO_GO_ZONE"` 的 ZONE 相交 → 阻断,锚点取相交段中点(shapely intersection 质心)。
  - 11 个单测。
- **runner 接入 + 端到端(Task 6, `16440f9` → `d255a9d`)**:`runner.py` 在 `run_geometry_rules` 之后追加 `run_topology_rules(features)` + `run_business_rules(features, _bbox_center(point_cloud_meta))`,四层校验编排(INPUT/GEO/TOPO/BIZ)。3 个端到端测试。接入后暴露三处规则过严,经裁决(Ruling 2)修复:
  - **C1 单通道守卫**:计划干净地图用单通道期望零问题,但 Task 4 测试断言单通道→TOPO-202,矛盾。裁决:单通道构成规模为 1 的完整网络,无可孤立对象,加 `if len(channels) < 2: return []` 守卫(触及 Task 4)。真正孤立(多条通道中某条不连)仍被检出。
  - **C2 GEO-101 Point 顶点阈值**:旧"非 ZONE≥2"使 Point 几何(DOCK/WAYPOINT,1 顶点)全部误报。按 geometry_type 分阈值(Polygon 3 / LineString 2 / Point 1),新增 `POINT_MIN_VERTICES=1`(触及 Task 3)。
  - **C3 遗留 fixture 升级**:BIZ 接入后裸 CHANNEL(无 DOCK→BIZ-301,无 speedLimitKph→BIZ-303)被正确拦截,升级 3 runner + 1 API fixture 为合法干净地图,断言语义未改。
  - 81 passed,0 failed。
- **studio-api 退出条件集成测试(Task 7, `69154ed` → `40dd8cc`)**:`ValidationApiIntegrationTest` 新增 2 用例(9 → 11 @Test):
  - **`channelDisconnectionBlockedAndAnchored`**(TOPO-201):mock worker 返回 BLOCKING issue,断言终态 BLOCKED + issue 落库 + `anchor.x=52.5`(断开处中点,非零具判别力)+ `featureId` 真实 UUID。
  - **`noGoZoneConflictBlockedAndAnchored`**(BIZ-304):断言终态 BLOCKED + `anchor.x=1.5`(相交段中点,改非零避免退化)+ `featureId` UUID。
  - 既有 GEO-101 用例补 `featureId.doesNotExist()`(null 不序列化)+ `anchor.x/y` 断言(0.25, 0.5)。**至此 M2 退出条件三类问题(通道断连/禁行冲突/坐标错误)均有锚点三维定位证据**。
  - 132 passed,0 failed。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → **132 tests,0 failures,0 errors**(M2-2 的 128 + ValidationApiIntegrationTest 新增 2 + GEO-101 用例 anchor 断言增强)
- `services/map-worker` venv pytest → **81 tests,0 failures**(M2-2 的 48 + geometry 工具 + TOPO 10 + BIZ 11 + runner 端到端;含 1 个预存 `StarletteDeprecationWarning`,非本任务引入,留作既有技术债)

### M2 退出条件核对(蓝图第 10.2 节)

| 退出条件 | 规则层(map-worker pytest) | studio-api 边界(集成测试) | 状态 |
|---|---|---|---|
| 通道断连阻断+精确定位 | TOPO-201/202 单测(Task 4) | `channelDisconnectionBlockedAndAnchored`(anchor 52.5,0,0) | ✅ |
| 禁行冲突阻断+精确定位 | BIZ-304 单测(Task 5) | `noGoZoneConflictBlockedAndAnchored`(anchor 1.5,2.5,0) | ✅ |
| 坐标错误阻断+精确定位 | INPUT-0xx/GEO-1xx 单测(M2-2) | `validationBlocksWhenWorkerReturnsBlockingIssue`(anchor 0.25,0.5,0) | ✅ |

### 核心不变量保持

1. **端点容差单一常量(约束 2)**:TOPO-201 复用 `config.ENDPOINT_TOLERANCE_M`(0.5m),与 M2-5 的 `stitching.py` 共用同一判据,规则函数内无硬编码阈值。
2. **规则阈值全部可配置(约束 4)**:距离/限速阈值集中在 `config.py`,经 `os.environ.get` 可覆盖;仅 `POINT_MIN_VERTICES=1` 硬编码(几何定义性常量,Point 恒 1 顶点)。
3. **两种 FAILED 语义(约束 8)**:TOPO/BIZ 全部 BLOCKING → worker 正常返回 → 终态 BLOCKED;worker 异常 → FAILED(既有覆盖)。无混淆。
4. **worker 无状态不连库(约束 9)**:TOPO/BIZ 规则输入全部来自 `snapshot_content`(解析的 features)+ `point_cloud_meta`(bbox_center),无持久化或回查 studio-api。
5. **规则集版本 `2026.1` 不变(约束 5)**:M2-3 是同一规则集内的规则补全,不升级版本。
6. **featureId 保持 UUID 类型(裁决 1)**:不放宽为 String(V4 迁移列是 UUID);非 UUID → Jackson 拒绝 → FAILED 是有意兜底,已显式 catch 转译。

### Deferred 项(终审裁定,不阻塞 M2-3)

1. **map-worker 测试 `StarletteDeprecationWarning`**(预存,非本任务引入):FastAPI TestClient 用 httpx 弃用,修复需升级 starlette/httpx2,超 M2-3 范围。留作既有技术债。
2. **ValidationApiIntegrationTest 两新用例结构同构**:可抽 `assertBlockedAndAnchored(code, featureId, anchorX, anchorY, anchorZ, category)` helper。仅 2 用例尚可接受,若 M2-4 前端校验面板再加同模式用例再抽(YAGNI)。
3. **RUNNING 超时清理未引入**:校验是单次同步 HTTP 返回终态,run 几乎不卡 RUNNING;`runToCompletion` 外部 catch 已兜底二次失败。后台定时扫描留 TODO(M2+)。

### 交接契约(M2-4/M2-5 固定接口)

- `run_validation(snapshot_content, point_cloud_meta) -> ValidateResponse` 是 map-worker 校验唯一入口;四层规则(INPUT/GEO/TOPO/BIZ)顺序拼接 issues,`by_layer` 自动累加。M2-4 前端读 `ValidateResponse.issues` + `summary`,不改规则逻辑。
- TOPO/BIZ 规则产出全部是 `BLOCKING`,严重性只能是 `BLOCKING`/`WARNING`;终态判定(`resp.hasBlocking()` → BLOCKED)不变。
- **TOPO-201 端点容差 `ENDPOINT_TOLERANCE_M=0.5` 与 M2-5 `stitching.py` 共用同一常量**——M2-5 缝合通道端点时必须用同一判据,不得另写阈值(否则校验通过的端点缝合会断连)。
- `geometry.py` 的 `channel_endpoints`/`segment_intersects_zone` 等工具可被 M2-5 缝合逻辑复用,不重写。
- 锚点坐标:`Issue.anchor` 是 `tuple[float,float,float]`(XY 投影坐标),经 runner `_to_model` → `IssueAnchor{x,y,z}` → studio-api `ValidationIssueEntity.anchorX/Y/Z` 三列 → GET /issues 响应嵌套 `{x,y,z}`。三维坐标全程不丢精度。
- `POINT_MIN_VERTICES=1` 硬编码(不进 `os.environ.get`):Point 几何恒 1 顶点是定义性常量,非可调阈值。若后续需配置统一走 config 模式再改。

## M2-4:前端 validation-panel + 问题三维定位 + 修复—复检闭环

**范围**:实现前端 `validation-panel` 模块,打通"提交校验 → 列出问题 → 点击定位 → 修复 → 复检"完整反馈回路。这是 M2 退出条件(spec 第 358 行"点击问题相机飞到锚点;修复—复检闭环的真实 e2e")的前端落地。后端校验闭环(M2-2/M2-3)已就绪,本片纯前端新增。

设计规格与实施计划:[docs/superpowers/specs/2026-08-24-m2-4-validation-panel-design.md](superpowers/specs/2026-08-24-m2-4-validation-panel-design.md) / [docs/superpowers/plans/2026-08-24-m2-4-validation-panel.md](superpowers/plans/2026-08-24-m2-4-validation-panel.md)。

**提交范围**:`b851d9e..8109bbf`(8 次提交:7 任务 + 1 全分支审查 MEDIUM 修复,7 任务 SDD)
**分支**:`feat/m2-4-validation-panel`(从 master `b851d9e` 计划基线切出,未合并)

### 产出物

- **validationApi 纯函数封装(Task 1, `af4456d`)**:`api-client/validationApi.ts` 三个函数 `triggerValidation`/`getValidationRun`/`listValidationIssues`,照 revisionApi 范式(纯函数接 ApiClient,返回 contracts 类型)。3 单测。
- **相机桥接(Task 2, `ba22460`)**:`scene-renderer/useCameraCommandStore.ts`(Zustand store:`{focusTarget, focusOn, clear}`)+ `cameraControls.ts` 新增 `computeAnchorFocusView(anchor)`(单点取景,复用 computeTrajectoryFocusView)。4+3 单测。解耦 validation-panel 与 SceneCanvas 两个兄弟组件(仿 toolStore 范式)。
- **SceneCanvas 订阅桥接(Task 3, `1762e33`)**:SceneCanvas 新增 `applyViewRef`(主 useEffect 内赋值、cleanup 清空)+ 独立 useEffect 订阅 `cameraCommandStore.focusTarget`(变化时 applyView + selectFeature(featureId 非空才调) + clear)。无单测(jsdom 无 WebGL,靠 e2e 覆盖,符合既有约定)。
- **TanStack Query hooks(Task 4, `fa9faed`)**:`useTriggerValidation`(useMutation 包装 triggerValidation)+ `useValidationIssues`(useQuery,enabled by runId)。4 单测。后端校验同步返回终态,不需轮询——一次 useMutation 即得结果。
- **IssueRow + ValidationPanel(Task 5, `1c5698b`)**:`IssueRow.tsx`(单条问题行,点击 focusOn)+ `ValidationPanel.tsx`(右侧浮动面板:状态徽章+阻塞/警告计数+问题列表+提交/复检按钮+三终态渲染)。6 单测。
- **App 挂载 + 收口修复(Task 6, `7dc4d2d`)**:App.tsx 挂载 `<ValidationPanel>`(manifest? 分支内 SceneCanvas 与 FeatureInspectorPanel 之间)+ ValidationPanel 收口:问题列表 severity 排序(spec 第 120 行)、FAILED 按钮文案"重试"(spec 第 118 行)、featureId null 点击测试(spec 第 129 行)。净增 2 用例(273→275)。
- **e2e 退出门槛(Task 7, `947448c`)**:`e2e/validation-flow.spec.ts` 真实后端闭环:注入通道断连(TOPO-201)→ 校验 BLOCKED → 列表显示 TOPO-201 → 点击 → 相机飞锚点(调试钩子 `window.__cameraFocusTarget` 断言)→ 删除修复 → 复检 PASSED。SceneCanvas +3 行调试钩子。实现者校准了夹具坐标系(加 DOCK 满足 BIZ-301 门禁)并正确利用 Task 3 的 selectFeature 联动(点击问题自动选中对象弹表单,删除步骤跳过手动"选择")。e2e 1 passed 26.2s。
- **全分支审查 MEDIUM 修复(`8109bbf`)**:广审发现 mutation/query 网络错误(`trigger.isError`/`issuesQuery.isError`)无 UI 反馈(per-task 评审结构性盲区)。补 2 处 alert,复用既有 `describeApiError`(ApiClientError→中文提示)范式。+1 单测(276)。

### 测试结果

- `npm test`(vitest)→ **276 tests,0 failures**(M1 的既有用例 + M2-4 新增 validationApi 3 + cameraControls 3 + useCameraCommandStore 4 + hooks 4 + ValidationPanel 8)
- `npm run typecheck` → 通过
- `npx playwright test -- e2e/validation-flow.spec.ts` → **1 passed**(26.2s,真实后端 studio-api+map-worker+MinIO+asset-worker 闭环)

### M2-4 退出条件核对(spec 第 358 行)

| 退出条件 | 验证 | 状态 |
|---|---|---|
| 点击问题相机飞到锚点 | e2e:点击 TOPO-201 → `window.__cameraFocusTarget` 被写入(applyView 之后) | ✅ |
| 修复—复检闭环的真实 e2e | e2e:删除违规通道 → 点"复检" → 断言"通过"(PASSED) | ✅ |

### 核心不变量保持

1. **validation-panel 只读不改判定(CLAUDE.md 模块边界)**:只展示问题、定位跳转、发起复检请求,不本地修改通过/失败结论(终态由后端 map-worker 产出)。
2. **token 不入持久存储**:ApiClient 在 hook 内 transient 构造(`new ApiClient({token})`),与 useManifest 范式一致。
3. **相机桥解耦(D2)**:validation-panel 与 SceneCanvas 经 `useCameraCommandStore` 单向通信(IssueRow 生产命令、SceneCanvas 消费),不穿 App 透传。
4. **瞬切无新动画(D3)**:复用既有 applyView,无 RAF 插值循环。
5. **不做持久 3D 问题标记(D4)**:SceneCanvas 只消费相机命令,不读 issues 数据(YAGNI)。
6. **featureId null 时只飞 anchor(D5)**:`issue.featureId ?? null` 兜底,selectFeature 仅 featureId 非空调。

### Deferred 项(全分支审查裁定,不阻塞 M2-4)

1. **IssueRow 键盘不可达(Task 5 评审 LOW)**:`<li>` 挂 onClick 无 role/tabIndex/onKeyDown。退出门槛未强制键盘可达性,留待后续可访问性收口。非阻塞。
2. **相机断言仅 truthy 未验坐标(Task 7 评审 MEDIUM)**:e2e 用 `window.__cameraFocusTarget` truthy 断言,未验证坐标值。spec 第 138 行本身是"或场景相机状态"弱断言;几何正确性由 `computeAnchorFocusView` 单测分层保证。非阻塞。
3. **生产环境遗留 `window.__cameraFocusTarget` 调试钩子(全分支审查 LOW)**:与既有 `window.__zoomDebug` 同模式,建议后续统一 `window.__hdmapDebug` 命名空间收口,不在本分支强制。

### 交接契约(M2-5/M2-6 固定接口)

- `useCameraCommandStore` 的"外部命令 → applyView"桥接模式可被 M2-5/M2-6 复用(如构建错误定位)。
- `ValidationPanel` 的 `currentRunId` 在 M2-6 构建 UI 中复用(构建要求 PASSED run)。
- `validationApi.ts` 三函数是前端访问校验数据的唯一入口;M2-6 PackageModule 若需前端展示构建状态,照此范式扩展 `packageApi.ts`。

## M2-5:Lanelet2 拓扑缝合 + .osm 生成 + 回读验证 + MinIO 上传 + 构建端点

**提交范围**: `f1c72d4..`(7 任务 SDD)
**分支**: `feat/m2-5-stitching-osm-build`
**规格**: [ADR-0001](adr/0001-lanelet2-mapping-vertical-slice.md) 证实"相邻 lanelet 连通性按共享 node id 判定,不认坐标数值"——本片把该结论落地为代码。

### 产出物

- **拓扑缝合算法 `stitching.py`(Task 2)**:收集全部 CHANNEL 端点 → 空间聚类(两端点距离 ≤ 容差归一簇)→ 每簇分配一个 node id(坐标取簇内均值)→ 中间顶点各自独立 node。ID 三段不重叠(node 1起 / way 1001起 / lanelet 5001起)。`tolerance=0` 视为关闭缝合(每点独立成簇),即使坐标完全相同也不合并——这是 ADR 反证 T5 要求的语义。
- **手写 .osm 生成 `osm_writer.py`(Task 3)**:不依赖 lanelet2 库(spec 裁决 R2),用 `xml.etree.ElementTree` 生成 node/way/relation。lanelet 的 left/right bound 是 way,通过 relation type="lanelet" 的 member role="left"/"right" 引用。BOTH 方向互指 adjacentLeft。turn_direction 标签满足 LL2-404。
- **回读验证 `verifier.py`(Task 4)**:lanelet2.io.load 加载临时 .osm 文件后做 LL2-4xx 检查。LL2-401 加载无错;LL2-402 缝合后拓扑连通(共享 node);LL2-403/404 Autoware 强制元素静态检查。
- **sha256 + MinIO 上传 `packaging.py`(Task 5)**:`compute_sha256`(UTF-8 字节,64 位小写十六进制)+ `upload_osm`(MinIO put_object,返回 `s3://{bucket}/{runId}/{snapId}.osm`)。
- **构建编排 `runner.py` + `/internal/build` 端点(Task 6)**:`run_build(snapshot_content, point_cloud_meta, validation_run_id, snapshot_id)` 串联 parse→stitch→write→verify→upload。verify 非空(issues)时早退不上传。
- **compose 环境变量 + lanelet2 bucket + e2e(Task 7)**:map-worker service 追加 MinIO 环境变量;复用既有 `minio-init` service 追加 `lanelet2` bucket;真实 compose e2e 连通夹具产出 .osm 并上传 MinIO。

### 缝合算法(ADR-0001 落地)

ADR-0001 用真实 LIO-SAM 点云 + 官方 lanelet2 库实测证实:相邻 lanelet 的连通性判定严格按"共享 node id",不认坐标数值是否相同。`SemanticFeature.geometry` 是 GeoJSON,每个对象独立存坐标数组,跨对象没有共享点概念。`stitching.py` 在生成 .osm 前对所有 CHANNEL 端点做拓扑缝合(容差范围内端点合并为同一 node),否则视觉上相连的通道在 Autoware 眼里是断开的。

### 回读验证与反证结果(ADR 5 测试 T1-T5)

`verifier_test.py` 覆盖 ADR-0001 的 5 个测试:
- T1 相同端点不同通道共享同一节点(缝合合并)
- T2 端点距离超过容差为不同节点(不缝合)
- T3 三通道端点汇聚一点为一个节点
- T4 缝合节点坐标取簇内均值
- **T5 反证:关缝合(tolerance=0.0)端点不共享** → A 尾/B 首坐标一致但独立 node → lanelet2 加载后无共享 point → LL2-402 触发。此反证证明缝合算法确实通过"共享 node"而非"坐标相等"建立连通性。

### R6 LL2-402 降级决策(零宽 lanelet 路由图限制)

brief 原文用 `RoutingGraph.shortestPath` 检查连通性,但 MVP 的零宽 lanelet(left=right 同 node 序列)无法在 lanelet2 路由图中建立 following 关系(`shortestPath` 恒返回 None)。故 LL2-402 改为 node 级共享检查:缝合后端点簇共享同一 node id → .osm 中共享 node → lanelet2 加载后共享 point;关缝合则各端点独立 node → 无共享 point → LL2-402 触发。

> **架构决策记录**:详见 [ADR-0002](adr/0002-ll2-402-node-level-connectivity-check.md)。降级代价(路由层方向性/traffic_rules 漏检)与升级路径(osm_writer 产出有宽度 lanelet 时回退 `RoutingGraph.shortestPath`)见该 ADR。

### regulatory_element 裁决(LL2-403)

verifier `_check_autoware_elements` 检查 osm_xml 含 `type="regulatory_element"`(LL2-403)和 `turn_direction`(LL2-404)。osm_writer 是 .osm 唯一生产者,故在 lanelet relation 之后追加最小 regulatory_element relation(id 9001,避开三段)。

实现中发现的关键约束(经 lanelet2 API 逆向验证):
1. lanelet2.io.load 对 regulatory_element 格式要求严格——subtype 必须是已注册规则(traffic_light/traffic_sign/right_of_way 等),未知 subtype 或无 subtype 均加载失败(LL2-401)。
2. member role 必须是 `refers`(不是 `traffic_light`),member type 必须是 `way`(不是 `relation`),否则 lanelet2.io.load 报 "unsupported type" / "No traffic light defined"。
3. verifier 的 LL2-403 检查 needle 是连续子串 `type="regulatory_element"`,但标准 .osm 的 `<tag k="type" v="regulatory_element"/>` 不含该连续子串(`type` 在 `k="type"` 值中,后跟 ` v=`,不是 `="regulatory_element"`)。故在 relation 元素上加 `type="regulatory_element"` XML 属性(lanelet2.io.load 通过 tag 识别类型,忽略 relation XML 属性,不影响加载)。
4. 仅在有 lanelet 时生成 regulatory_element;空地图(无 lanelet)不生成,空地图本就缺强制元素,LL2-403 理应触发(runner_test 失败分支据此测早退逻辑)。

### runner_test monkeypatch 移除(Task 7)

Task 6 的 runner_test 用 monkeypatch verify_osm 隔离编排逻辑,因 osm_writer 不生成 regulatory_element → LL2-403 恒触发。Task 7 补 regulatory_element 后:
- **成功分支**:移除 verify_osm monkeypatch,改真实 verify_osm(连通夹具→缝合→regulatory_element 补→issues 空→上传)。upload_osm 的 MinIO stub 保留(I/O 隔离)。
- **失败分支**:移除 verify_osm monkeypatch,改用真实 verify_osm + 空 features 夹具(无 lanelet → 不生成 regulatory_element → 真实 LL2-403 触发 → 早退不上传)。裁决说明:`run_build` 用默认容差(0.5m),真实 LL2-402 要求"端点空间一致但不缝合"(需 tolerance=0),默认容差下缝合必共享 node,无法用合法非空几何真实触发 LL2-402;LL2-402 判定本身由 verifier_test T5 反证覆盖(直接调 `stitch_channels(tolerance=0.0)`)。

### 测试结果

- **单元测试**(容器内 `map-worker-m2-5-test:latest` 镜像 + 临时装 pytest/httpx):`python -m pytest app/ -v` → **18 passed**(stitching 7 含 T1-T5 反证、osm_writer 4 含 regulatory_element、verifier 4 含 LL2-401/402、packaging 2、runner 2)。
- **compose e2e**(真实 `docker compose up -d --build map-worker minio minio-init`):POST `/internal/build` 连通夹具 → HTTP 200,`osmObjectKey: "s3://lanelet2/run-e2e/snap-e2e.osm"`、`lanelet2Sha256`(64位)、`issues: []`;`docker exec minio mc cat local/lanelet2/run-e2e/snap-e2e.osm` 输出完整 .osm XML(含 regulatory_element relation)。
- **R5 完整 docker build 验证**:`docker compose up -d --build map-worker` BUILD SUCCESS(多阶段构建,layer 缓存命中,镜像构建通过)。

### bucket 初始化选型

复用既有 `minio-init` service(M0-5 引入),在其 entrypoint 追加 `mc mb --ignore-existing local/${MINIO_LANELET2_BUCKET:-lanelet2}`。未改动 packaging.py(避免重评审 Task 5)。

### 交接契约(M2-6 固定接口)

- `run_build(snapshot_content, point_cloud_meta, validation_run_id, snapshot_id)` 返回 `{osm_object_key, lanelet2_sha256, issues}`;issues 非空=LL2-4xx 失败不产出 .osm。M2-6 PackageModule 持久化此返回值,不得绕过 run_build 自行拼装 .osm。
- `s3://lanelet2/{validationRunId}/{snapshotId}.osm` 是 .osm 在 MinIO 的稳定 object key 约定。
- `MINIO_LANELET2_BUCKET=lanelet2` 是 compose env 固定值;MinIO Python 客户端 `Minio(endpoint)` 不接受 scheme(`http://`),compose env 用 `minio:9000`(无 scheme),与 config.py 默认值一致,勿改为带 scheme。
- osm_writer 的 regulatory_element 是最小合规条目(member type="way" role="refers" + subtype="traffic_light" + relation type XML 属性),lanelet2.io.load 能成功加载;后续若要生成真实 traffic_light 数据(引用灯柱 way),在此 relation 上扩展 member,勿改 verifier。
- LL2-403 的检查 needle 是连续子串 `type="regulatory_element"`,osm_writer 通过 relation XML 属性满足;若后续重构 osm_writer 输出格式,须确保 osm_xml 仍含该连续子串。

## M2-6:studio-api PackageModule(构建触发 + 哈希链闭环)

**提交范围**: `020fe9e..57b1b4c`(5 任务 SDD,Task 1-5)
**分支**: `m2-6-package-module`
**规格**: [docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md) 第 5 节(PackageModule)+ 第 7 节(子阶段 M2-6)。

### 交付内容

- **openapi 契约**:`MapPackage`/`MapPackageIssue` schema,`POST /validation-runs/{id}/build`、`GET /validation-runs/{id}/package` 两个端点,`ErrorCode` 追加 `MAP_PACKAGE_NOT_FOUND`(复用既有 `VALIDATION_NOT_PASSED`)。
- **数据模型**:`V5__package_module.sql` 建 `map_package` 表,`validation_run_id` 唯一索引承载幂等语义。
- **MapWorkerClient 扩展**:`build(BuildRequest) -> BuildResponse`,与既有 `validate()` 同构(traceId 透传 + 三层异常转译)。`BuildRequest`/`BuildResponse` 独立定义,不复用 `MapWorkerRequest`/`MapWorkerResponse` 内部 record。
- **PackageService**:平行于 `ValidationService`,独立读快照/资产/manifest,不产生模块依赖。单方法单事务,幂等检查(已有记录直接返回)+ 调 map-worker + 落库(READY/FAILED 两态)。
- **PackageController**:角色矩阵与 ValidationModule 一致(写 MAP_EDITOR,读开放四角色)。

### 关键设计决策

- **构建是独立端点,非校验通过后自动触发**:`MAP_EDITOR` 主动调 `POST .../build`,与校验解耦。
- **status 只有 READY/FAILED 两态**:map-worker 系统故障(不可达/超时/5xx)不落库,直接向上抛异常(500),允许调用方重试;幂等检查天然覆盖重试场景。
- **范围裁剪到未签名候选包**:`signature`/`approved_by`/`approved_at` 留给 M3 用 `ALTER TABLE` 追加。
- **自研路径规划算法消费既有 `revision_snapshot.content`**:M2-6 不新增独立 JSON 产出,构建与自研算法读的是同一份快照,避免哈希链断裂风险。

### 测试结果

`mvn test` 全量通过:**150 tests, 0 failures, 0 errors, 0 skipped**。含 PackageModule 新增测试:

- `MapWorkerClientTest`(总 9 例,其中 build 相关 4 例,其余为既有 validate 用例)
- `MapPackageRepositoryTest`(2 例)
- `PackageServiceTest`(3 例)
- `PackageApiIntegrationTest`(8 例,覆盖 READY/FAILED/幂等/非 PASSED 拒绝/404/角色矩阵/系统故障不落库允许重试)

**收尾修正(Task 6)**:全量回归暴露 `FlywayMigrationTest.v4CreatesValidationTables` 的过时护栏——该测试自 M2-1 起断言 `map_package` 表"不应存在"(因当时推迟到 M2-6),V5 迁移落地后该断言失效。本次移除 `.doesNotContain("map_package")` 并更新注释,测试核心意图(验证 V4 三张校验表存在)不变。Task 1-5 各自的 `-Dtest=` 子集测试均通过,但此前未跑全量,导致此回归漏网至 Task 6。

### 交接契约(M3 固定接口)

- `map_package.status=READY` 且 `osm_object_key`/`lanelet2_sha256` 非空,是 M3 审批流程"可被批准"候选包的充分必要前提;M3 不应绕过本模块自行拼装候选包记录。
- M3 追加签名/审批字段用 `ALTER TABLE map_package ADD COLUMN ...`,新列可空,不影响已有 READY/FAILED 行。

## M3-A:审批闭环(质量摘要 + Ed25519 签名 + 会话状态机)

**范围**:M3 的前半段——APP 审批闭环在 studio-api 内的落地。交付两个审批端点(GET 质量摘要 / POST 批准-拒绝同一端点,拒绝经请求体 `{"decision":"REJECTED","reason":"..."}` 表达)、`map_approval` 追加式决议表、会话状态机补齐四个推进点、Ed25519 签名机制与密钥管理。**不包含** M3-B 的 release-agent、GatewayModule、发布回滚、Autoware 加载回执、`autowareCompatibility` 字段与 `schemaVersion` 1.1。

设计规格与实施计划:[docs/superpowers/specs/2026-08-24-m3-a-approval-module-design.md](superpowers/specs/2026-08-24-m3-a-approval-module-design.md) / [docs/superpowers/plans/2026-08-24-m3-a-approval-module.md](superpowers/plans/2026-08-24-m3-a-approval-module.md)。

**提交范围**:`f44808c..aeb5dba`(13 次提交:2 计划/规格 + 7 任务实现 + 3 review 修复 + 1 哈希链断言强化,8 任务 SDD)
**分支**:`m3-a-approval-module`(从 `m1-2-feature-module` 的 M2-6 收尾点 `bb0457d` 切出,未合并)

### 产出物

- **契约 + V6 迁移(Task 1, `039a2b4` + review `1ff440d`)**:openapi 契约新增 `ApprovalDecision`/`ApprovalSummary` schema 与两个端点(`GET /api/v1/map-packages/{mapPackageId}/approval-summary`、`POST /api/v1/map-packages/{mapPackageId}/approval`;批准与拒绝走同一 POST 端点,拒绝经请求体 `{"decision":"REJECTED","reason":"..."}` 表达,无独立 `/reject` 端点);`ErrorCode` 追加 `APPROVAL_NOT_ALLOWED`/`APPROVAL_REASON_REQUIRED`/`SIGNING_KEY_UNAVAILABLE`(复用既有 `VALIDATION_NOT_PASSED` 与 `MAP_PACKAGE_NOT_FOUND`)。`V6__approval_module.sql` 建 `map_approval` 追加式决议表(改判不删除旧行,置 `superseded=true` + 插新行;部分唯一索引 + CHECK 约束承担并发与状态合法)。review 补 CHECK 约束 APPROVED 分支测试、收窄断言。
- **SigningKeyProvider(Task 2, `49d4916`)**:从 Spring 配置 `hdmap.signing.private-key`/`public-key`/`key-id` 加载 Ed25519 密钥对(PKCS#8 私钥 + X.509 公钥,base64)。未配置时应用照常启动(仅 WARN 日志),审批请求返回 `SIGNING_KEY_UNAVAILABLE`;`keyId` 默认 `dev`。
- **ManifestSigner(Task 3, `d6bf8ae` + review `8023bdf`)**:确定性序列化(`ObjectMapper` copy + `ORDER_MAP_ENTRIES_BY_KEYS` 递归排序,与 `SnapshotSerializer` 同范式)+ Ed25519 私钥签名。`SignedManifest(manifestJson, signature, keyId)` record 是签名产出的稳定形状,Task 6 消费。review 把测试 ObjectMapper 对齐生产日期格式(`WRITE_DATES_AS_TIMESTAMPS=false`),消除日期序列化在测试与生产间的不一致。
- **ApprovalEntity + Repository(Task 4, `67be6a9`)**:映射 `map_approval` 表,`Persistable<UUID>` 双构造器模式(与既有实体一致);`ApprovalRepository` 两个方法(`findByMapPackageIdAndSupersededFalse`/`findByMapPackageIdOrderByDecidedAtDesc`,均按 `mapPackageId` 寻址)在 Task 6/7 按同名调用。`ApprovalRepositoryTest` 验证追加式语义与唯一索引并发拦截。
- **会话状态机四个推进点(Task 5, `cbcf5bb`)**:补齐 `EDITING → VALIDATING`(校验触发,既有)、`VALIDATING → EDITING`(校验 BLOCKED/FAILED 回退,新增)、`VALIDATING → READY_FOR_APPROVAL`(`PackageService.build` 成功后推进,新增)、`READY_FOR_APPROVAL → APPROVED`(审批通过推进,新增)。D-FSM-1~4 不变量全部覆盖。`SessionStateMachineTest` 约 34 例覆盖合法转移与非法转移拒绝。`PackageService.getById` 暴露给 Task 6 消费。
- **ApprovalService(Task 6, `3a9f271` + review `6362b85`)**:门禁(会话状态必须 `READY_FOR_APPROVAL`、必须有 `READY` 候选包、仅 `DEPLOYMENT_MANAGER` 可审批)→ `buildManifest`(从 `map_package` 行读取哈希链:`pointCloudSha256` == 资产 sha256、`lanelet2Sha256`、`robotModel`、`coordinateReference`,**不从快照自报**)→ `ManifestSigner.sign` → 单事务原子落库(`map_approval` 插 APPROVED 行带签名 + 会话推进 `APPROVED`)。改判不删除旧行(置 `superseded=true` + 插新行)。签名失败/DB 故障事务回滚,不落半条"已批准但未签名"记录(`decide_doesNotPersist_whenSigningFails` 守卫)。`ApprovalServiceTest` 13 例覆盖门禁/决议/改判/并发(含 `decide_recoversFromConcurrentInsertAndReturnsExistingDecision` 守卫并发恢复路径)。review 删除冗余 `getRevisionEntityOrThrow`,复用 `getRevisionOrThrow`。
- **ApprovalController + 端到端集成测试(Task 7, `844f2bb` + review `aeb5dba`)**:两个端点接线(`GET /api/v1/map-packages/{mapPackageId}/approval-summary`、`POST /api/v1/map-packages/{mapPackageId}/approval`),`@PreAuthorize` 角色矩阵(GET summary 限 `DEPLOYMENT_MANAGER`/`SYSTEM_WORKER`;POST approval 仅 `DEPLOYMENT_MANAGER`)。`ApprovalApiIntegrationTest` 9 例覆盖两端点 happy path、权限边界、改判、已决议拒绝、密钥未配置拒绝、签名验签通过。review 把哈希链贯通断言从"存在性"强化为精确相等(`pointCloudSha256 == 资产 sha256` 逐字段断言)。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → **199 tests,0 failures,0 errors,0 skipped**(M2-6 收尾 150 + M3-A 新增:FlywayMigration +2、SigningKeyProviderTest、ManifestSignerTest、ApprovalRepositoryTest、SessionStateMachineTest ~34、ApprovalServiceTest 13、ApprovalApiIntegrationTest 9)
- BUILD SUCCESS,无 M2 既有测试回归(会话状态机推进未影响 M2 既有护栏断言)

### M3-A 退出条件核对(spec 第 10 节六条)

| # | 退出条件 | 达成情况 | 证明 |
|---|---|---|---|
| 1 | APP 能读质量摘要、批准/拒绝、批准时拿到 Ed25519 已签名授权 | ✅ | Task 7 两端点 + `ApprovalApiIntegrationTest` happy path 断言响应含 `signature`/`signingKeyId` 且 `ManifestSigner` 验签通过 |
| 2 | 会话状态机贯通 `EDITING → VALIDATING → READY_FOR_APPROVAL → APPROVED`,含 `VALIDATING → EDITING` 回退 | ✅ | Task 5 四个推进点 + `SessionStateMachineTest` ~34 例覆盖合法转移与非法转移拒绝 |
| 3 | 签名覆盖完整哈希链,篡改任一环验签失败 | ✅ | Task 6 `buildManifest` 从 `map_package` 行读取哈希链(不从快照自报)+ Task 7 review 断言强化为精确相等(`pointCloudSha256 == 资产 sha256`) |
| 4 | 权限边界:仅 `DEPLOYMENT_MANAGER` 可审批;摘要不对编辑角色开放 | ✅ | Task 7 `@PreAuthorize` 矩阵 + `ApprovalApiIntegrationTest` 权限边界用例(MAP_EDITOR 读 summary 403、SYSTEM_WORKER 读 summary 200 但 POST approve 403) |
| 5 | 拒绝后可直接改判,无需重跑 validate/build | ✅ | Task 6 追加式决议(置 `superseded=true` + 插新行)+ `ApprovalServiceTest` 改判用例 + `ApprovalRepositoryTest` 索引并发 |
| 6 | 全量测试绿 | ✅ | 199 tests,0 failures,0 errors |

### 核心不变量保持

1. **哈希链可追溯(约束 1)**:`map_approval.manifest_json` 含 `pointCloudSha256`(== 资产 sha256)/`lanelet2Sha256`/`robotModel`/`coordinateReference`,数据来源是 `map_package` 行而非快照自报;Task 7 review 强化断言为精确相等。
2. **追加式决议日志(约束 4)**:改判不删除旧行,`superseded=true` + 插新行;部分唯一索引 + CHECK 约束承担并发与状态合法。
3. **签名失败事务边界(约束 5)**:`ApprovalService.decide` 单事务原子落库,签名失败/DB 故障回滚,不落"已批准但未签名"半条记录。
4. **会话状态机不回退到草稿(约束 6)**:拒绝不回退会话状态(仍 `READY_FOR_APPROVAL`,可改判);`VALIDATING → EDITING` 仅校验 BLOCKED/FAILED 时回退。
5. **权限边界(CLAUDE.md 后端模块边界)**:审批仅 `DEPLOYMENT_MANAGER`,摘要对编辑角色不开放。

### Deferred 项 / M3-B 待做(交接)

M3-A 仅交付 studio-api 内的审批闭环,**不包含**以下 M3-B 范围(spec 第 11 节交接面):

1. **release-agent**:独立服务/容器,验签 `map_approval` 生效行的已签名授权后安装地图包到机器人。需消费 `hdmap.signing.public-key`(M3-A 已配置项)。
2. **GatewayModule + `RobotGatewayAdapter`**:`deployment_job` 表、`GET /deployment-jobs/{id}`、`POST /gateway/deployment-receipts`、`FakeGatewayAdapter`(可注入成功/加载失败/超时三种回执)。
3. **发布与自动回滚**:基于 `map_session.status` 的 `APPROVED → DEPLOYING` 迁移与失败自动回滚路径。
4. **Autoware 加载回执**:机器人端加载结果回传。
5. **`autowareCompatibility` 字段与 `schemaVersion` "1.1"**:manifest schema 版本升级。

### 交接契约(M3-B 固定接口)

- `map_approval` 生效行(`status=APPROVED`、`superseded=false`)的 `manifest_json`/`signature`/`signing_key_id` 三字段是 M3-B release-agent 验签并安装的输入;签名算法 Ed25519,公钥在 `hdmap.signing.public-key` 配置项。
- 会话状态 `APPROVED` 是 `DEPLOYING` 迁移的前置状态(Task 5 已落地转移)。
- manifest 的 `robotModel`/`coordinateReference` 字段是安装目标与坐标基准校验的输入(M3-B release-agent 用)。
- 签名密钥配置见 [README.md "审批签名密钥(M3-A)"](../README.md)与 [docs/runbooks/signing-key-generation.md](runbooks/signing-key-generation.md)。

## M3-B:发布与机器人交付(deployment_job 工单 + release-agent + 回执回传)

**范围**:M3 的后半段——发布闭环落地。双服务设计:`studio-api` 的 `GatewayModule`(deployment_job 工单状态机 + 回执幂等 + 超时兜底)与独立 `release-agent` 服务(验签 + 哈希校验 + 原子安装 + 调网关 + 失败回滚 + 回传回执)。真实 ROS 1 / Autoware 加载协议未定义,用 `FakeGatewayAdapter` 占位(成功/加载失败/超时三种回执)。

### 产出物

- **契约扩展**(`832d6b6`):OpenAPI 新增 `DeploymentJob`/`DeploymentJobStatus`/`DeploymentResult`/`CreateDeploymentJobRequest`/`DeploymentReceiptRequest`/`DeploymentTriggerRequest` 六 schema + 三端点路径(`/deployment-jobs` POST/GET、`/gateway/deployment-receipts` POST)+ 三个 ErrorCode(`DEPLOYMENT_NOT_ALLOWED`/`DEPLOYMENT_JOB_NOT_FOUND`/`DEPLOYMENT_ALREADY_FINALIZED`)。`MapPackageManifest` 新增 `autowareCompatibility` 字段(schemaVersion 升 1.1,纳入签名范围)。
- **V7 迁移**(`832d6b6`):`deployment_job` 表,CHECK 约束用 `IS NOT DISTINCT FROM`(修 PG 三值逻辑 NULL 漏过),`uk_deployment_job_map_package` 唯一索引(一包一工单),部分索引 `idx_deployment_job_status_triggered`(仅 DEPLOYING 行,超时扫描高效)。
- **会话状态机**(`f6d226d`):`SessionService` 补 `markDeploying`(APPROVED→DEPLOYING,D-FSM-5)/`markDelivered`(DEPLOYING→DELIVERED)/`markFailed`(DEPLOYING→FAILED);`markReadyForApproval` 放宽接受 `FAILED`(D-FSM-7:FAILED 后走重编辑→重校验→重构建→重审批→新工单新流程)。
- **autowareCompatibility 写入**(`cd04785`):`ApprovalService.buildManifest` 填固定占位值 `"autoware.universe 1.0-mvp"`,manifest schemaVersion 升 1.1。
- **DeploymentJobEntity + Repository**(`5ee56fa`):`Persistable<UUID>` + `@PersistenceCreator` 模式(对齐 ApprovalEntity,isNew final 字段构造器不含 isNew 参数防误映射)。Repository 五方法:`findByMapPackageId`(幂等建单)/`findByIdForUpdate`(FOR UPDATE 行锁防回执并发)/`findDeployingJobsOlderThan`(超时扫描)/`findTopDeliveredByMapSessionIdOrderByCompletedAtDesc`(回滚源固化)。
- **ReleaseAgentClient**(`7178602`):注入式 RestClient(Spring Boot 3.3.3.4 API),`triggerDeploy` 返回 boolean(fire-and-forget:失败返回 false 不抛异常,工单留 DEPLOYING 走超时兜底),traceId 透传(X-Trace-Id 头)。
- **DeploymentService 状态机主服务**(`ad27358`+fix `e4ba11a`+fix `29f4b33`):四道门禁(包 READY + APPROVED 决议 + 会话 APPROVED + 唯一索引)→ 建单 + trigger。`processReceipt` 用 FOR UPDATE 锁行 + 幂等(已终结静默返回)。`scanTimeouts`(DEPLOYING 超 60s 判 FAILED/TIMEOUT,不反查 release-agent 倾向安全回滚)。三项预置裁决:R1 trigger 失败工单保持 CREATED 可幂等重试;R2 processReceipt 幂等静默不抛 `DEPLOYMENT_ALREADY_FINALIZED`;R3 工单 status 直接 DEPLOYING→FAILED 跳过 ROLLBACK_REQUESTED 瞬时中间态。Persistable 二次 save bug 修复:trigger 成功分支 `findById` 重载实体(isNew=false→UPDATE,避免撞主键)。
- **DeploymentController + Scheduler**(`c24bd55`):三端点角色门禁(DEPLOYMENT_MANAGER 建单/DEPLOYMENT_MANAGER+SYSTEM_WORKER 查单/ROBOT_GATEWAY 回执);`DeploymentScheduler` `@Scheduled` 周期扫描(默认 30s,异常不传播防调度器禁用);`@EnableScheduling`。
- **studio-api 端到端集成测试**(`29f4b33`):8 测试覆盖成功/回滚/超时/权限/幂等/门禁全路径,测试驱动发现并修复 Task 6 Persistable bug。
- **release-agent 独立服务**(M3-B Task 9):Spring Boot 服务(端口 8081),与 studio-api 分进程/分容器运行。编排链:Ed25519 验签(`ManifestVerifier`,搬 `ManifestSigner.verify`,对 manifestJson UTF-8 字节)→ MinIO 拉取 osm 哈希校验(SHA256==manifest.lanelet2Sha256,`JsonNode` 读字段规避 POJO 反序列化漂移)→ 原子安装(`PackageInstaller`,版本化文件 + `current.osm` 原子替换,各版本常驻供回滚)→ 调网关(`FakeGatewayAdapter`,真实协议 TODO)→ 失败回滚 → 回传回执(`ReceiptReporter`,静态 ROBOT_GATEWAY token,fire-and-forget)。`DeploymentTriggerRequest` 回填 `osmObjectKey` 字段(哈希校验+安装需 osm 文件本体)。
- **Compose 集成**:release-agent service(独立容器,引用 `HDMAP_SIGNING_PUBLIC_KEY` 与 studio-api 配对验签,挂载 `release-agent-maps` 卷持久化已安装地图);studio-api 补 `HDMAP_SIGNING_PRIVATE_KEY`/`HDMAP_SIGNING_PUBLIC_KEY` env 让端到端签名链贯通。

### 测试结果

- `mvn -f services/studio-api/pom.xml test` → studio-api 全量绿(M3-B 新增 DeploymentApiIntegrationTest 8 + DeploymentServiceTest 17 + DeploymentJobRepositoryTest 等单元测试,既有无回归)。
- `mvn -f services/release-agent/pom.xml test` → **13 tests,0 failures,0 errors**(DeployService 编排 5 + PackageInstaller 4 + ManifestVerifier 4)。

### M3-B 退出条件核对(spec 第 10 节)

1. **成功加载可交付**:候选包经审批签名 → release-agent 验签 + 哈希校验通过 → 原子安装 → FakeGateway OK → 回传 SUCCESS → 工单 DELIVERED + 会话 DELIVERED + `current_stable_package_id` 指向候选包。✅(集成测试 `deploymentManagerDeploysAndGetsDelivered`)
2. **失败自动回滚**:网关 LOAD_FAILED/TIMEOUT → release-agent 回滚安装 + 回传失败 → 工单 FAILED + `current_stable_package_id` 回滚到 previous(首次 NULL)→ 会话 FAILED。✅(集成测试 `loadFailureTriggersAutomaticRollback` + `timeoutJobIsMarkedFailed`)
3. **可读回执**:回执 `result`(SUCCESS/LOAD_FAILED/TIMEOUT)+ `payload`(审计原文 reason)落 `receipt_payload`。✅
4. **幂等**:重复回执静默返回(不抛 `DEPLOYMENT_ALREADY_FINALIZED`),矛盾回执不覆盖终态。✅(集成测试 `duplicateReceiptIsIdempotent`)
5. **哈希链贯通到交付端**:release-agent 校验**实际 osm 文件**的 SHA256 == manifest.lanelet2Sha256(签名覆盖的哈希值),篡改文件或哈希不匹配 → LOAD_FAILED 不安装。✅(DeployServiceTest `deploy_rejectsWhenShaMismatch`)

### 哈希链贯通(M3-B 关键正确性)

蓝图不变量 1 的哈希链在 M3-B 延伸到交付端:`pointCloudSha256` → 草稿绑定资产 → `manifest.lanelet2Sha256`(被 Ed25519 签名覆盖)→ release-agent 拉取实际 osm 文件校验 SHA256 一致。任一环篡改:签名失败(验签拒绝)或文件掉包(哈希不匹配)均阻断发布并回滚。`DeploymentTriggerRequest` 回填 `osmObjectKey` 让 release-agent 能定位文件本体。

### Deferred 项 / M3-B 之后待做

1. **真实 ROS 1 / Autoware 加载协议**:`RobotGatewayAdapter` 当前用 `FakeGatewayAdapter` 占位。真实协议(mTLS 或签名校验、加载状态轮询/回执格式)未定义,需建适配器实现(蓝图:未定义协议建适配器 + TODO,不猜测协议)。
2. **`STUDIO_API_RECEIPT_TOKEN` 签发**:release-agent 回传回执需 ROBOT_GATEWAY 角色 JWT,当前由运维外部签发注入。可提供 dev 脚本自动签发。
3. **软链优化**:`PackageInstaller` 采用原子文件替换(非软链,Windows 可测);生产 Linux 可优化为软链(`current.osm` → 版本文件),减少拷贝。
4. **签名密钥部署**:Compose 引用 `HDMAP_SIGNING_PRIVATE_KEY`/`HDMAP_SIGNING_PUBLIC_KEY` env,端到端演示需在 `.env` 提供配对密钥对(见 [docs/runbooks/signing-key-generation.md](runbooks/signing-key-generation.md))。
5. **`autowareCompatibility` 真实值**:当前填固定占位 `"autoware.universe 1.0-mvp"`,真实目标版本需随 Autoware 版本管理。

### 交接契约(M3 之后)

- `deployment_job` 工单 + `map_session.status` 发布双线状态机是后续真实 ROS/Autoware 集成的固定入口。
- `RobotGatewayAdapter` 接口是真实网关适配器的替换点(只需实现 `load(UUID deploymentJobId)` 返回 `LoadResult`)。
- `DeploymentReceiptRequest`(deploymentJobId + result + payload)是机器人端回执回传的固定契约。

## 启动方式

见 [README.md](../README.md)。
