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

运行 studio-api 测试套件(含 Testcontainers 启动 PostGIS 容器):

```bash
mvn -f services/studio-api/pom.xml test
# 14 tests, 0 failures:
#   AssetApiIntegrationTest(5) + GeneratedContractsSmokeTest(2) +
#   FlywayMigrationTest(1) + SecurityBaselineTest(2) +
#   SessionApiIntegrationTest(3) + StudioApiApplicationTests(1)
```

dev profile 下可通过 `POST /api/v1/dev/token` 签发测试 JWT 令牌(5 角色)。

> 完整应用(asset-worker、Web 前端、端到端夹具)将随 M0-3 至 M0-5 计划逐步接入,详见 `docs/superpowers/plans/` 与 `docs/implementation-status.md`。
