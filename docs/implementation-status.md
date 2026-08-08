# 实现状态

> 按 M0 → M1 → M2 → M3 里程碑顺序推进。每个里程碑必须跑通集成测试和端到端演示夹具后方可进入下一个。本文件随各子计划完成而更新。

## 里程碑总览

| 里程碑 | 范围 | 状态 |
|---|---|---|
| M0-1 | Workspace、共享 contracts、Docker Compose 基础设施 | ✅ 完成(审查 MERGEABLE) |
| M0-2 | PostGIS 迁移、Studio API(会话/点云资产登记) | ✅ 完成(1 Important 已修复,7 Minor 延期 M0-3) |
| M0-3 | asset-worker(点云哈希、分块、LOD manifest) | ⏳ 待开始 |
| M0-4 | Web 前端只读 3D 点云/轨迹浏览器 | ⏳ 待开始 |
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
- 鉴权: JWT,5 角色,`@PreAuthorize` 方法级;`SecurityConfig` 无状态;dev profile 下 `POST /api/v1/dev/token` 签发测试令牌
- 错误模型: `ApiError{code,message,traceId,details}`,`ErrorCode` 枚举由 contracts 生成;401/403/400/404/409 统一走 `GlobalExceptionHandler`/`exceptionHandling`
- M0-3 待补: `GET /point-cloud-assets/{assetId}` 端点(M0-1 deferred 项)、`GlobalExceptionHandler` 兜底、`@Valid` 接入 hibernate-validator、并发注册竞争优雅化

## 启动方式

见 [README.md](../README.md)。
