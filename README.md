# Web HD Map Studio

园区轮式保安机器人高清语义地图生产工作台。

> 完整产品与工程方案见 `Web_HD_Map_Studio_完整方案与Claude_Code实施蓝图.md` 及 `docs/`。当前仓库按 M0 → M1 → M2 → M3 里程碑顺序实现,详见 `CLAUDE.md`。

## 启动方式(M0-1:workspace/contracts/compose 骨架)

```bash
# 1. 安装依赖、生成 contracts 类型、类型检查、lint
pnpm run bootstrap

# 2. 启动基础设施(PostGIS + MinIO)
cp infra/compose/.env.example infra/compose/.env
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d

# 3. 构建并测试 studio-api(会自动生成 Java 端 contracts 模型)
mvn -q -f services/studio-api/pom.xml test
```

> 完整应用(会话 API、asset-worker、Web 前端)将随 M0-2 至 M0-5 计划逐步接入,详见 `docs/superpowers/plans/`。
