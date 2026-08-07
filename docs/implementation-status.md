# 实现状态

> 按 M0 → M1 → M2 → M3 里程碑顺序推进。每个里程碑必须跑通集成测试和端到端演示夹具后方可进入下一个。本文件随各子计划完成而更新。

## 里程碑总览

| 里程碑 | 范围 | 状态 |
|---|---|---|
| M0-1 | Workspace、共享 contracts、Docker Compose 基础设施 | ✅ 完成(审查 MERGEABLE) |
| M0-2 | PostGIS 迁移、Studio API(会话/点云资产登记/分块 manifest) | ⏳ 待开始 |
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

## 启动方式

见 [README.md](../README.md)。
