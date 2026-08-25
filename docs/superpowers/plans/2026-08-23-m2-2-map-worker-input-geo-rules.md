# M2-2: map-worker 服务骨架 + INPUT/GEO 规则 + studio-api 校验闭环 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 建立首个 Python 服务 `services/map-worker`,实现坐标/几何基础层与 INPUT/GEO 规则,并把 studio-api 的 `ValidationRun` 从 `RUNNING` 推进到终态(`PASSED`/`BLOCKED`/`FAILED`),端到端跑通一次校验。

**Architecture:** map-worker 是无状态 Python/FastAPI 服务,不连数据库,由 studio-api 同步 HTTP 调用。studio-api 在事务内冻结快照+建 `RUNNING` run,提交后另起方法同步调 map-worker 的 `POST /internal/validate`,拿回 issues + summary 回写终态。快照自洽(`content` 含 source 段的 assetId/sha256/srid/origin),worker 据此判 INPUT-0xx 无需回查库。TOPO/BIZ 规则、拓扑缝合、`.osm` 生成留给 M2-3/M2-5。

**Tech Stack:** Python 3.11 + FastAPI + pydantic + shapely + pytest;Java 21 + Spring Boot 3(RestClient 新建 `MapWorkerClient`);Docker(多阶段镜像);docker-compose 集成。

**Spec:** `docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md`(第 349-361 行定义 M2-2 范围;第 84-99 行定义架构与全局约束)

## Global Constraints

规格与前置调研核实的项目级约束,每个任务隐式遵守:

1. **`coordinates.py` 是 lat/lon 反算的唯一实现。** 公式(ADR-0001 已实测):`lat = origin_lat + y / 111320`,`lon = origin_lon + x / (111320 * cos(origin_lat))`。占位 lat/lon 不能全填相同值,否则所有点投影重合产生假阳性连通。M2-2 只在 INPUT 规则的反证测试里用到反算结果的可区分性,不直接做连通性判定。
2. **端点容差单一常量,校验与构建共用。** 默认 0.5m。M2-2 只定义常量(供 M2-3 TOPO-201 与 M2-5 缝合共用),不实现 TOPO 规则。
3. **规则阈值全部可配置**,默认值集中在 Worker 配置(`config.py`),不硬编码在规则函数体内。
4. **`RULE_SET_VERSION = "2026.1"`** 已在 `ValidationService`(M2-1),worker 回写终态时不改此值。
5. **哈希链完整性:** `PointCloudAsset.sha256 → revisionSnapshotHash → validationRunId`。M2-2 回写终态后,run 必须指向 M2-1 冻结的同一 `snapshotId`。
6. **两个 FAILED 语义不可混淆:** `status=FAILED`=系统故障(worker 崩溃/超时/快照读取失败,用户重试);`status=BLOCKED`=业务结论(存在 BLOCKING issue,用户去修)。worker 调用异常一律映射为 `FAILED`,worker 正常返回 BLOCKING issue 映射为 `BLOCKED`。
7. **snapshot 自洽:** `revision_snapshot.content` 存的是 `SnapshotSerializer` 产出的整份规范化 JSON,根对象 `{schemaVersion, revisionId, source:{pointCloudAssetId, pointCloudSha256, srid, origin:{x,y,z}}, features:[...], relations:[...]}`,所有键字典序排序。worker 拿到 `snapshotContent` 即可判 INPUT-0xx,不连库。
8. **事务边界:** 冻结快照+建 RUNNING run 是一个 `@Transactional`(M2-1 已实现);同步调 worker + 回写终态必须**在冻结事务提交后**另起,不得在原 `@Transactional` 内同步发 HTTP(会持有 DB 连接)。
9. **map-worker 无状态不连库**,所有持久化由 studio-api 负责(与 asset-worker 边界一致)。
10. **traceId 透传:** Java 侧 `MapWorkerClient` 从 MDC 取 `traceId` 作为 `X-Trace-Id` 请求头发出;worker 在响应日志关联。asset-worker 模式里未实现透传,M2-2 补上。
11. **map-worker 是 Python,不参与 openapi-generator 的 Java/TS 生成。** `POST /internal/validate` 的 JSON 形状在本计划"内部契约"节手写定义,Java DTO 与 Python pydantic model 各自实现,不进 `packages/contracts`。
12. **map-worker 目录不放 `package.json`**,自然被 pnpm workspace 的 `services/*` 通配忽略(无 package.json 的目录被 pnpm 忽略),无需额外排除动作。
13. **BIZ-303 限速上限**是 M2-3 范围,M2-2 不涉及任何 BIZ 规则。

---

## 内部契约(map-worker `/internal/validate`)

规格第 298-307 行定义。此形状是 Java `MapWorkerClient` DTO 与 Python pydantic model 的共同契约源,不进 openapi 生成。

### 请求 `POST /internal/validate`

```json
{
  "snapshotId": "uuid",
  "snapshotContent": "<整份规范化 JSON 字符串,见约束 7>",
  "pointCloudMeta": {
    "srid": 4547,
    "origin": {"x": 1.0, "y": 2.0, "z": 3.0},
    "sha256": "abc123...",
    "boundingBox": {"minX": -55.0, "minY": -154.0, "minZ": 0.0, "maxX": 355.0, "maxY": 96.0, "maxZ": 20.0}
  }
}
```

- `snapshotContent` 是 `RevisionSnapshotEntity.content` 的原样字符串。
- `pointCloudMeta` 由 studio-api 从 `PointCloudAsset` 组装(含 `boundingBox`,M2-1 未存但可从 manifest 或资产字段取——见任务 8 核实)。
- 无鉴权(内部端点,与 asset-worker `/internal/process-asset` 一致,标注 `TODO(M3)` mTLS)。

### 响应(200)

```json
{
  "issues": [
    {
      "code": "GEO-101",
      "severity": "BLOCKING",
      "message": "CHANNEL 顶点数不足,至少需要 2 个",
      "featureId": "uuid 或省略",
      "anchor": {"x": 1.5, "y": 2.5, "z": 0.0}
    }
  ],
  "summary": {
    "blockingCount": 1,
    "warningCount": 0,
    "byLayer": {"INPUT": 0, "GEO": 1, "TOPO": 0, "BIZ": 0}
  }
}
```

- `issues` 空数组 = 校验通过(无问题)。
- `severity` 取值 `BLOCKING` / `WARNING`。
- `featureId` 跨对象问题(INPUT-0xx)省略;对象级问题必填。
- `anchor` 三维坐标必填(相机飞行目标),`byLayer` 按规则前缀(INPUT/GEO/TOPO/BIZ)分组计数。

### 响应(400/500)

- 400:请求体不合法(快照 JSON 解析失败、缺字段)→ `{code, message}`。studio-api 映射为 `status=FAILED`(系统故障,快照本身是 studio-api 冻结的,解析失败是 bug)。
- 500:worker 内部异常 → `{code:"INTERNAL_ERROR", message:"validation failed"}`。studio-api 映射为 `status=FAILED`。

---

## 文件结构

```text
services/map-worker/
  pyproject.toml              # Python 项目配置,依赖锁定
  Dockerfile                  # 多阶段:builder(装依赖) + runtime(slim)
  .dockerignore
  app/
    __init__.py
    main.py                   # FastAPI 应用工厂 + /health + /internal/validate 路由
    config.py                 # 配置项(env 读取,阈值默认值集中于此)
    coordinates.py            # ★ 唯一 lat/lon 反算实现(约束 1)
    geometry.py               # shapely 封装:自交、闭合、相交、端点距离、包围盒判定
    features.py               # GeoJSON 解析 → 内部几何模型(Feature/Geometry dataclass)
    models.py                 # pydantic 请求/响应模型(内部契约)
    validation/
      __init__.py
      rules_input.py          # INPUT-001 / INPUT-002
      rules_geometry.py       # GEO-101 ~ GEO-106
      runner.py               # 规则编排、问题聚合、summary 生成
      result.py               # Issue / Severity / ValidationSummary dataclass
  tests/
    __init__.py
    conftest.py               # 共享 fixture(快照构造器、坐标基准)
    test_coordinates.py
    test_features.py
    test_geometry.py
    test_rules_input.py
    test_rules_geometry.py
    test_runner.py
    test_api.py               # FastAPI TestClient 端到端

services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/
  MapWorkerClient.java        # 新建:Java 侧 HTTP 客户端,调 /internal/validate(RestClient)
  MapWorkerConfig.java        # 新建:配置 RestClient bean(base-url + 超时,从 application.yml 注入)
  MapWorkerCallException.java # 新建:worker 调用失败异常(4xx/5xx/超时 → FAILED)
  MapWorkerRequest.java       # 新建:请求 DTO(内部契约 Java 侧)
  MapWorkerResponse.java      # 新建:响应 DTO(内部契约 Java 侧)
  ValidationService.java     # 修改:新增 runToCompletion 推进终态,拆分事务边界

services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/
  ManifestService.java        # 新建:从 ManifestController 抽出的 manifest.json 读取(DRY,供校验取包围盒)
  ManifestController.java     # 修改:委托给 ManifestService(行为保持)

services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/
  MapWorkerClientTest.java    # 新建:MockRestServiceServer 测错误映射/traceId 透传
  ValidationServiceTest.java  # 新建:runToCompletion 编排单测(mock MapWorkerClient + ManifestService)
  ValidationApiIntegrationTest.java  # 修改:新增"终态推进"集成用例(mock MapWorkerClient)

services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/
  ManifestServiceTest.java    # 新建:manifest 读取单测(MinIO stub)

services/studio-api/src/main/resources/application.yml  # 修改:加 map-worker 配置块
infra/compose/docker-compose.yml   # 修改:加 map-worker 服务块 + studio-api 加 MAP_WORKER_URL
infra/compose/.env.example          # 修改:加 MAP_WORKER 相关变量
```

---

## Task 1: Python 项目骨架 + Dockerfile + compose 集成

**Files:**
- Create: `services/map-worker/pyproject.toml`
- Create: `services/map-worker/Dockerfile`
- Create: `services/map-worker/.dockerignore`
- Create: `services/map-worker/app/__init__.py`
- Create: `services/map-worker/app/main.py`
- Create: `services/map-worker/app/config.py`
- Create: `services/map-worker/app/models.py`
- Modify: `infra/compose/docker-compose.yml`
- Modify: `infra/compose/.env.example`
- Modify: `services/studio-api/src/main/resources/application.yml`

**Interfaces:**
- Produces: `services/map-worker/app/main.py` 暴露 `GET /health` → `{"status":"UP"}` 与 `POST /internal/validate`(任务 1 只占位返回空 issues,任务 7 接真实规则);`app/config.py` 的 `Settings` 类(各阈值默认值);`app/models.py` 的 pydantic 模型。

- [ ] **Step 1: 写 `pyproject.toml`**

```toml
[project]
name = "map-worker"
version = "0.1.0"
requires-python = ">=3.11"
dependencies = [
    "fastapi>=0.115.0",
    "uvicorn[standard]>=0.30.0",
    "pydantic>=2.9.0",
    "shapely>=2.0.0",
]

[project.optional-dependencies]
dev = [
    "pytest>=8.3.0",
    "httpx>=0.27.0",  # FastAPI TestClient 依赖
]

[tool.pytest.ini_options]
testpaths = ["tests"]
```

- [ ] **Step 2: 写 `app/config.py`(阈值默认值集中于此,约束 3)**

```python
"""配置项:所有规则阈值默认值集中于此,不硬编码在规则函数体内(约束 3)。"""
import os

# 端点容差:校验(TOPO-201)与构建(缝合)共用同一常量(约束 2),默认 0.5m
ENDPOINT_TOLERANCE_M = float(os.environ.get("MAP_WORKER_ENDPOINT_TOLERANCE_M", "0.5"))

# 几何规则阈值
CHANNEL_FACILITY_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_CF", "2"))
ZONE_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_ZONE", "3"))
CHANNEL_MIN_LENGTH_M = float(os.environ.get("MAP_WORKER_MIN_CHANNEL_LENGTH", "1.0"))

# 占位 lat/lon 反算基准(从快照 source.origin 取,非全局 env)
# 这里只放反算用到的地球半径常数
METERS_PER_DEGREE_LAT = 111320.0
```

- [ ] **Step 3: 写 `app/models.py`(内部契约的 pydantic 侧)**

```python
"""map-worker 内部契约的 pydantic 模型(见计划"内部契约"节)。

不进 packages/contracts openapi 生成(约束 11),Java 侧 MapWorkerResponse 各自实现。

JSON 键统一 camelCase(与内部契约文档、Java DTO 一致):Python 字段保持 snake_case
(Pythonic),用 alias_generator=to_camel 让序列化/反序列化的 JSON 键是 camelCase
(snapshotId / pointCloudMeta / boundingBox / minX / blockingCount / byLayer)。
populate_by_name=True 允许构造时用字段名(测试代码用字段名构造)。
"""
from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class CamelModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class BoundingBox(CamelModel):
    min_x: float
    min_y: float
    min_z: float
    max_x: float
    max_y: float
    max_z: float


class Origin(CamelModel):
    x: float
    y: float
    z: float


class PointCloudMeta(CamelModel):
    srid: int
    origin: Origin
    sha256: str
    bounding_box: BoundingBox


class ValidateRequest(CamelModel):
    snapshot_id: str
    snapshot_content: str
    point_cloud_meta: PointCloudMeta


class IssueAnchor(CamelModel):
    x: float
    y: float
    z: float


class ValidationIssueModel(CamelModel):
    code: str
    severity: str  # BLOCKING | WARNING
    message: str
    feature_id: str | None = None
    anchor: IssueAnchor


class ValidationSummaryModel(CamelModel):
    blocking_count: int
    warning_count: int
    by_layer: dict[str, int]


class ValidateResponse(CamelModel):
    issues: list[ValidationIssueModel]
    summary: ValidationSummaryModel
```

- [ ] **Step 4: 写 `app/main.py`(Fastify 对应物:FastAPI,占位端点)**

```python
"""map-worker FastAPI 入口。

模式沿用 asset-worker(M0-3):无状态、不连数据库、内部端点无鉴权(约束 9)。
POST /internal/validate 在任务 7 接真实规则,本任务先返回空 issues 占位。
"""
from fastapi import FastAPI

from app.models import ValidateResponse, ValidationSummaryModel


def create_app() -> FastAPI:
    app = FastAPI(title="map-worker")

    @app.get("/health")
    async def health() -> dict:
        # 与 asset-worker /health 形状一致
        return {"status": "UP"}

    @app.post("/internal/validate", response_model=ValidateResponse)
    async def validate() -> ValidateResponse:
        # 占位:任务 7 接 runner 跑真实规则
        return ValidateResponse(
            issues=[],
            summary=ValidationSummaryModel(
                blocking_count=0, warning_count=0,
                by_layer={"INPUT": 0, "GEO": 0, "TOPO": 0, "BIZ": 0},
            ),
        )

    return app


app = create_app()
```

- [ ] **Step 5: 写 Dockerfile(多阶段,镜像 asset-worker 的分层思路)**

```dockerfile
# 阶段 1:装依赖(利用层缓存)
FROM python:3.11-slim AS builder
WORKDIR /app
COPY pyproject.toml .
RUN pip install --no-cache-dir --prefix=/install .

# 阶段 2:运行时(精简)
FROM python:3.11-slim
WORKDIR /app
# 运行时只需 curl 做健康检查(与 asset-worker healthcheck 一致)
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /install /usr/local
COPY app ./app
EXPOSE 4001
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "4001"]
```

- [ ] **Step 6: 写 `.dockerignore`**

```
__pycache__/
*.pyc
.pytest_cache/
tests/
.git/
```

- [ ] **Step 7: 加 compose 服务块(镜像 asset-worker 块,改端口/上下文)**

在 `infra/compose/docker-compose.yml` 的 `asset-worker` 块后追加:

```yaml
  map-worker:
    build:
      context: ../..
      dockerfile: services/map-worker/Dockerfile
    environment:
      - PORT=4001
      # 端点容差等阈值走默认值,需要覆盖时在此加 env
    ports:
      - "4001:4001"
    depends_on:
      studio-api:
        condition: service_healthy
    healthcheck:
      test: ["CMD", "curl", "-fsS", "http://localhost:4001/health"]
      interval: 5s
      timeout: 5s
      retries: 10
```

注:map-worker 不连库,**不** depends_on postgres。depends_on studio-api healthy 是因为 studio-api 调它前需就绪(虽 studio-api 调 worker 不依赖 worker 先起,但 healthcheck 顺序利于 `waitForComposeHealth`)。

- [ ] **Step 8: 加 studio-api 的 map-worker 配置块**

在 `services/studio-api/src/main/resources/application.yml` 追加:

```yaml
map-worker:
  base-url: ${MAP_WORKER_URL:http://localhost:4001}
  timeout-ms: ${MAP_WORKER_TIMEOUT_MS:30000}
```

在 `infra/compose/.env.example` 追加:

```
# map-worker 内部端点(studio-api 调用)
MAP_WORKER_URL=http://map-worker:4001
MAP_WORKER_TIMEOUT_MS=30000
```

并在 `docker-compose.yml` 的 `studio-api` 服务块 `environment` 追加 `- MAP_WORKER_URL=http://map-worker:4001`、`- MAP_WORKER_TIMEOUT_MS=30000`。

- [ ] **Step 9: 本地验证镜像构建 + /health**

```bash
docker compose -f infra/compose/docker-compose.yml build map-worker
docker compose -f infra/compose/docker-compose.yml up -d map-worker
curl -fsS http://localhost:4001/health
# 期望: {"status":"UP"}
docker compose -f infra/compose/docker-compose.yml down
```

- [ ] **Step 10: 验证 `/internal/validate` 占位端点**

```bash
curl -fsS -X POST http://localhost:4001/internal/validate \
  -H "Content-Type: application/json" \
  -d '{"snapshotId":"test","snapshotContent":"{}","pointCloudMeta":{"srid":4547,"origin":{"x":0,"y":0,"z":0},"sha256":"x","boundingBox":{"minX":0,"minY":0,"minZ":0,"maxX":1,"maxY":1,"maxZ":1}}}'
# 期望: issues=[], summary 全 0
```

- [ ] **Step 11: Commit**

```bash
git add services/map-worker/ infra/compose/docker-compose.yml infra/compose/.env.example services/studio-api/src/main/resources/application.yml
git commit -m "feat(map-worker): Python 服务骨架 + Dockerfile + compose 集成"
```

---

## Task 2: coordinates.py — lat/lon 反算唯一实现

**Files:**
- Create: `services/map-worker/app/coordinates.py`
- Create: `services/map-worker/tests/test_coordinates.py`

**Interfaces:**
- Produces: `reverse_project(origin_lat, origin_lon, x, y) -> (lat, lon)`,约束 1 的唯一实现。
- Consumes: `app/config.py` 的 `METERS_PER_DEGREE_LAT`。

**说明:** M2-2 不做连通性判定(TOPO 是 M2-3),反算结果只在 INPUT 规则的反证测试与未来缝合复用。但本任务先把唯一实现落地,避免 M2-3/M2-5 各自实现一遍漂移(ADR-0001 踩坑)。

- [ ] **Step 1: 写失败测试 `test_coordinates.py`**

```python
"""coordinates.py 测试(约束 1:唯一反算实现)。"""
from app.coordinates import reverse_project


def test_reverse_project_origin_returns_origin():
    # 原点本身反算应回到原 origin 经纬度
    lat, lon = reverse_project(origin_lat=30.0, origin_lon=120.0, x=0.0, y=0.0)
    assert lat == 30.0
    assert lon == 120.0


def test_reverse_project_y_affects_lat():
    # y 影响 lat(向北 y 正),x 不应影响 lat
    lat0, _ = reverse_project(30.0, 120.0, x=0.0, y=1113.2)  # ~0.01 度
    assert lat0 > 30.0
    lat1, _ = reverse_project(30.0, 120.0, x=1000.0, y=0.0)
    assert lat1 == 30.0  # x 不影响 lat


def test_reverse_project_distinct_points_do_not_collapse():
    # ADR 踩坑:占位 lat/lon 全填相同值会让所有点投影重合(假阳性连通)
    # 反证:两个不同的局部坐标必须产出不同的 (lat, lon)
    lat_a, lon_a = reverse_project(30.0, 120.0, x=0.0, y=0.0)
    lat_b, lon_b = reverse_project(30.0, 120.0, x=100.0, y=100.0)
    assert (lat_a, lon_a) != (lat_b, lon_b)


def test_reverse_project_x_scaled_by_cos_latitude():
    # lon 变化 = x / (111320 * cos(origin_lat));低纬度 cos 大,同样 x 产出的 lon 变化小
    _, lon_low_lat = reverse_project(origin_lat=10.0, origin_lon=120.0, x=1113.2, y=0.0)
    _, lon_high_lat = reverse_project(origin_lat=80.0, origin_lon=120.0, x=1113.2, y=0.0)
    # 高纬度 cos 小,lon 变化更大
    assert abs(lon_high_lat - 120.0) > abs(lon_low_lat - 120.0)
```

- [ ] **Step 2: 运行测试,确认失败(模块不存在)**

```bash
cd services/map-worker && python -m pytest tests/test_coordinates.py -v
```
期望:ImportError / ModuleNotFoundError。

- [ ] **Step 3: 写实现 `coordinates.py`**

```python
"""lat/lon 反算的唯一实现(约束 1,ADR-0001 第 2 节踩坑记录)。

公式(ADR-0001 已实测):
  lat = origin_lat + y / 111320
  lon = origin_lon + x / (111320 * cos(origin_lat))

占位 lat/lon 不能全填相同值,否则所有点投影重合产生假阳性连通。
校验与构建都从这里导入,不允许各自实现(约束 1)。
"""
import math

from app.config import METERS_PER_DEGREE_LAT


def reverse_project(origin_lat: float, origin_lon: float, x: float, y: float) -> tuple[float, float]:
    """局部坐标 (x,y) → 占位经纬度 (lat, lon),保证不同点不退化重合。"""
    lat = origin_lat + y / METERS_PER_DEGREE_LAT
    lon = origin_lon + x / (METERS_PER_DEGREE_LAT * math.cos(math.radians(origin_lat)))
    return lat, lon
```

- [ ] **Step 4: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_coordinates.py -v
```
期望:4 passed。

- [ ] **Step 5: Commit**

```bash
git add services/map-worker/app/coordinates.py services/map-worker/tests/test_coordinates.py
git commit -m "feat(map-worker): coordinates.py 唯一 lat/lon 反算实现"
```

---

## Task 3: features.py — GeoJSON 解析 → 内部几何模型

**Files:**
- Create: `services/map-worker/app/features.py`
- Create: `services/map-worker/tests/test_features.py`
- Create: `services/map-worker/tests/conftest.py`

**Interfaces:**
- Consumes: 快照 JSON 的 `features` 数组(M2-1 `SnapshotSerializer` 产出,每个 feature 是 `{id, featureType, geometry:{type,coordinates}, properties:{...}}`)。
- Produces: `ParsedFeature` dataclass + `parse_features(snapshot_content: str) -> list[ParsedFeature]`、`parse_source(snapshot_content: str) -> dict`。

**说明:** 快照 `source` 段与 `features` 段都在同一份 `snapshotContent` JSON 里。worker 解析一次拿全。不引入外部 GeoJSON 库——坐标结构简单(Point/LineString/Polygon),手写解析足够且无歧义。

- [ ] **Step 1: 写 `conftest.py` 共享 fixture(快照构造器)**

```python
"""共享 fixture:构造自洽快照 JSON 供规则测试复用。"""
import json

import pytest


def make_snapshot(features=None, origin=None, sha256="abc123", srid=4547, asset_id="22222222-2222-2222-2222-222222222222"):
    """构造与 SnapshotSerializer 输出形状一致的快照 JSON 字符串。

    根对象键字典序(与序列化器一致):
      {features, revisionId, schemaVersion, source}
    source: {pointCloudAssetId, pointCloudSha256, srid, origin:{x,y,z}}
    """
    origin = origin or {"x": 0.0, "y": 0.0, "z": 0.0}
    snap = {
        "schemaVersion": "1.0",
        "revisionId": "11111111-1111-1111-1111-111111111111",
        "source": {
            "pointCloudAssetId": asset_id,
            "pointCloudSha256": sha256,
            "srid": srid,
            "origin": origin,
        },
        "features": features or [],
        "relations": [],
    }
    return json.dumps(snap, sort_keys=True)


@pytest.fixture
def empty_snapshot():
    return make_snapshot()


@pytest.fixture
def waypoint_snapshot():
    return make_snapshot(features=[
        {
            "id": "33333333-3333-3333-3333-333333333333",
            "featureType": "WAYPOINT",
            "geometry": {"type": "Point", "coordinates": [1.0, 2.0, 0.0]},
            "properties": {"taskType": "PATROL_POINT"},
        }
    ])


@pytest.fixture
def channel_snapshot():
    return make_snapshot(features=[
        {
            "id": "33333333-3333-3333-3333-333333333333",
            "featureType": "CHANNEL",
            "geometry": {"type": "LineString", "coordinates": [[0.0, 0.0, 0.0], [10.0, 0.0, 0.0]]},
            "properties": {"direction": "FORWARD", "speedLimitKph": 5, "width": 2.0},
        }
    ])
```

- [ ] **Step 2: 写失败测试 `test_features.py`**

```python
"""features.py 解析测试。"""
import pytest

from app.features import parse_features, parse_source


def test_parse_empty_features(empty_snapshot):
    assert parse_features(empty_snapshot) == []


def test_parse_waypoint(waypoint_snapshot):
    feats = parse_features(waypoint_snapshot)
    assert len(feats) == 1
    f = feats[0]
    assert f.id == "33333333-3333-3333-3333-333333333333"
    assert f.feature_type == "WAYPOINT"
    assert f.geometry_type == "Point"
    assert f.coordinates == [[1.0, 2.0, 0.0]]
    assert f.properties == {"taskType": "PATROL_POINT"}


def test_parse_channel_linestring(channel_snapshot):
    feats = parse_features(channel_snapshot)
    f = feats[0]
    assert f.geometry_type == "LineString"
    assert f.coordinates == [[0.0, 0.0, 0.0], [10.0, 0.0, 0.0]]


def test_parse_polygon():
    snap = '{"schemaVersion":"1.0","revisionId":"r","source":{"pointCloudAssetId":"a","pointCloudSha256":"s","srid":4547,"origin":{"x":0,"y":0,"z":0}},"features":[{"id":"z","featureType":"ZONE","geometry":{"type":"Polygon","coordinates":[[[0,0,0],[1,0,0],[1,1,0],[0,0,0]]]},"properties":{}}],"relations":[]}'
    feats = parse_features(snap)
    assert feats[0].geometry_type == "Polygon"
    assert feats[0].coordinates == [[[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 0, 0]]]


def test_parse_source(empty_snapshot):
    src = parse_source(empty_snapshot)
    assert src["pointCloudSha256"] == "abc123"
    assert src["srid"] == 4547
    assert src["origin"] == {"x": 0.0, "y": 0.0, "z": 0.0}


def test_parse_invalid_json_raises():
    with pytest.raises(ValueError):
        parse_features("not json")
```

- [ ] **Step 3: 运行测试,确认失败**

```bash
cd services/map-worker && python -m pytest tests/test_features.py -v
```
期望:ImportError。

- [ ] **Step 4: 写实现 `features.py`**

```python
"""GeoJSON 解析 → 内部几何模型。

不引入外部 GeoJSON 库:Point/LineString/Polygon 坐标结构简单,手写解析无歧义。
快照根对象:{schemaVersion, revisionId, source, features, relations}(键字典序)。
"""
import json
from dataclasses import dataclass, field


@dataclass(frozen=True)
class ParsedFeature:
    id: str
    feature_type: str
    geometry_type: str
    coordinates: list  # Point→[[x,y,z]] 统一为外层 list;LineString→[[x,y,z],...];Polygon→[[[x,y,z],...]]
    properties: dict = field(default_factory=dict)


def _load(snapshot_content: str) -> dict:
    try:
        return json.loads(snapshot_content)
    except json.JSONDecodeError as e:
        raise ValueError(f"快照 JSON 解析失败: {e}") from e


def parse_source(snapshot_content: str) -> dict:
    """解析快照 source 段(assetId/sha256/srid/origin)。"""
    return _load(snapshot_content)["source"]


def parse_features(snapshot_content: str) -> list[ParsedFeature]:
    """解析快照 features 数组 → ParsedFeature 列表。

    Point coordinates [x,y,z] 统一包成 [[x,y,z]] 与 LineString 同构,便于规则处理。
    """
    data = _load(snapshot_content)
    result = []
    for f in data.get("features", []):
        geo = f["geometry"]
        coords = geo["coordinates"]
        if geo["type"] == "Point":
            coords = [coords]  # [x,y,z] → [[x,y,z]]
        result.append(ParsedFeature(
            id=f["id"],
            feature_type=f["featureType"],
            geometry_type=geo["type"],
            coordinates=coords,
            properties=f.get("properties", {}),
        ))
    return result
```

- [ ] **Step 5: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_features.py -v
```
期望:6 passed。

- [ ] **Step 6: Commit**

```bash
git add services/map-worker/app/features.py services/map-worker/tests/test_features.py services/map-worker/tests/conftest.py
git commit -m "feat(map-worker): features.py GeoJSON 解析与内部几何模型"
```

---

## Task 4: geometry.py — shapely 几何封装

**Files:**
- Create: `services/map-worker/app/geometry.py`
- Create: `services/map-worker/tests/test_geometry.py`

**Interfaces:**
- Produces: `points_of(feature)`、`length_m(coords)`、`is_self_intersecting(polygon_ring)`、`is_closed(ring)`、`has_adjacent_duplicates(coords)`、`is_within_bbox(point, bbox)`、`feature_centroid(feature)`、`segment_midpoint(a, b)`。
- Consumes: `ParsedFeature`(Task 3)、shapely 2.x。

**说明:** shapely 只用于二维 XY(Z 不参与拓扑/自交判定,园区地面以 XY 为主)。所有函数纯函数,便于单测。

**关键约定:** Polygon 的 `ParsedFeature.coordinates` 是 `[[外环]]`(GeoJSON 原始结构,见 Task 3 `test_parse_polygon`)。规则层不应直接遍历嵌套结构,统一通过 `points_of(feature)` 拿到"外环点列表"(Polygon 取 `coordinates[0]`,LineString/Point 取 `coordinates` 本身),后续所有几何判定都在这个平坦点列表上操作。

- [ ] **Step 1: 写失败测试 `test_geometry.py`**

```python
"""geometry.py shapely 封装测试。"""
from app.geometry import (
    points_of, length_m, is_self_intersecting, is_closed, has_adjacent_duplicates,
    is_within_bbox, feature_centroid, segment_midpoint,
)
from app.features import ParsedFeature


def test_points_of_linestring():
    f = ParsedFeature("id", "CHANNEL", "LineString", [[0, 0, 0], [1, 0, 0]], {})
    assert points_of(f) == [[0, 0, 0], [1, 0, 0]]


def test_points_of_polygon_takes_exterior_ring():
    # Polygon coordinates 是 [[外环]],points_of 应返回外环(平坦点列表)
    ring = [[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 0, 0]]
    f = ParsedFeature("id", "ZONE", "Polygon", [ring], {})
    assert points_of(f) == ring


def test_points_of_point():
    f = ParsedFeature("id", "WAYPOINT", "Point", [[1, 2, 3]], {})
    assert points_of(f) == [[1, 2, 3]]


def test_length_m_linestring():
    coords = [[0.0, 0.0, 0.0], [3.0, 4.0, 0.0]]
    assert length_m(coords) == 5.0


def test_length_m_zero_for_single_point():
    assert length_m([[1.0, 2.0, 0.0]]) == 0.0


def test_is_self_intersecting_clean_polygon():
    ring = [[0, 0, 0], [10, 0, 0], [10, 10, 0], [0, 10, 0], [0, 0, 0]]
    assert is_self_intersecting(ring) is False


def test_is_self_intersecting_bowtie():
    # 蝴蝶结形(自交)
    ring = [[0, 0, 0], [10, 10, 0], [10, 0, 0], [0, 10, 0], [0, 0, 0]]
    assert is_self_intersecting(ring) is True


def test_is_closed_true():
    ring = [[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 0, 0]]
    assert is_closed(ring) is True


def test_is_closed_false():
    ring = [[0, 0, 0], [1, 0, 0], [1, 1, 0]]
    assert is_closed(ring) is False


def test_has_adjacent_duplicates_true():
    coords = [[0, 0, 0], [1, 1, 0], [1, 1, 0], [2, 2, 0]]
    assert has_adjacent_duplicates(coords) is True


def test_has_adjacent_duplicates_false():
    coords = [[0, 0, 0], [1, 1, 0], [2, 2, 0]]
    assert has_adjacent_duplicates(coords) is False


def test_is_within_bbox():
    bbox = {"minX": 0, "minY": 0, "minZ": 0, "maxX": 10, "maxY": 10, "maxZ": 10}
    assert is_within_bbox([5, 5, 5], bbox) is True
    assert is_within_bbox([15, 5, 5], bbox) is False


def test_feature_centroid_channel():
    f = ParsedFeature("id", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]], {})
    cx, cy, cz = feature_centroid(f)
    assert cx == 5.0 and cy == 0.0 and cz == 0.0


def test_feature_centroid_polygon():
    # Polygon 嵌套坐标,feature_centroid 必须先取外环(闭合正方形,质心 (5,5))
    ring = [[0, 0, 0], [10, 0, 0], [10, 10, 0], [0, 10, 0], [0, 0, 0]]
    f = ParsedFeature("id", "ZONE", "Polygon", [ring], {})
    cx, cy, _ = feature_centroid(f)
    assert cx == 5.0 and cy == 5.0


def test_segment_midpoint():
    assert segment_midpoint([0, 0, 0], [4, 0, 2]) == (2.0, 0.0, 1.0)
```

- [ ] **Step 2: 运行测试,确认失败**

```bash
cd services/map-worker && python -m pytest tests/test_geometry.py -v
```
期望:ImportError。

- [ ] **Step 3: 写实现 `geometry.py`**

```python
"""shapely 几何封装(二维 XY 为主,Z 不参与拓扑判定)。

所有函数纯函数,便于单测。shapely 用于自交/相交判定;长度/包围盒/质心手写。
"""
import math

from shapely.geometry import LineString, Polygon

from app.features import ParsedFeature


def _xy(c):
    return (c[0], c[1])


def points_of(feature: ParsedFeature) -> list:
    """统一取出"要参与几何判定的平坦点列表"。

    Polygon 的 coordinates 是 [[外环, ...内环]],取外环(coordinates[0]);
    LineString/Point 的 coordinates 本身就是点列表,原样返回。
    规则层只调这个,不直接遍历嵌套结构。
    """
    if feature.geometry_type == "Polygon":
        return feature.coordinates[0] if feature.coordinates else []
    return feature.coordinates


def length_m(coords: list) -> float:
    """LineString 总长度(米,XY 距离累加,Z 忽略)。"""
    if len(coords) < 2:
        return 0.0
    total = 0.0
    for a, b in zip(coords, coords[1:]):
        total += math.hypot(b[0] - a[0], b[1] - a[1])
    return total


def is_self_intersecting(ring: list) -> bool:
    """多边形外环是否自交。ring 含闭合的末点。"""
    if len(ring) < 4:
        return False
    # shapely Polygon 会自动闭合,去掉末点避免重复
    pts = [_xy(c) for c in ring[:-1]] if ring[0] == ring[-1] else [_xy(c) for c in ring]
    poly = Polygon(pts)
    return not poly.is_valid  # 自交等多边形 is_valid=False


def is_closed(ring: list) -> bool:
    """多边形首尾点是否一致(闭合)。"""
    return len(ring) >= 4 and ring[0] == ring[-1]


def has_adjacent_duplicates(coords: list) -> bool:
    """相邻顶点是否重复(零长度线段)。"""
    return any(a == b for a, b in zip(coords, coords[1:]))


def is_within_bbox(point: list, bbox: dict) -> bool:
    """点是否落在点云包围盒内(XY 判定,Z 宽松)。"""
    return (bbox["minX"] <= point[0] <= bbox["maxX"]
            and bbox["minY"] <= point[1] <= bbox["maxY"])


def feature_centroid(feature: ParsedFeature) -> tuple[float, float, float]:
    """对象几何中心(XY 用 shapely,Z 取均值)。"""
    # 统一用 points_of:Polygon 取外环,避免遍历嵌套结构
    coords = points_of(feature)
    if not coords:
        return (0.0, 0.0, 0.0)
    if feature.geometry_type == "Point":
        x, y, z = coords[0]
        return (x, y, z)
    xy = [_xy(c) for c in coords]
    shape = LineString(xy) if feature.geometry_type == "LineString" else Polygon(xy)
    c = shape.centroid
    z = sum(c2[2] if len(c2) > 2 else 0.0 for c2 in coords) / len(coords)
    return (c.x, c.y, z)


def segment_midpoint(a: list, b: list) -> tuple[float, float, float]:
    """两点的中点(用于锚点=断开处/相交段中点)。"""
    return ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, (a[2] + b[2]) / 2 if len(a) > 2 else 0.0)
```

- [ ] **Step 4: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_geometry.py -v
```
期望:15 passed。

- [ ] **Step 5: Commit**

```bash
git add services/map-worker/app/geometry.py services/map-worker/tests/test_geometry.py
git commit -m "feat(map-worker): geometry.py shapely 几何封装"
```

---

## Task 5: result.py + rules_input.py — INPUT-0xx 规则

**Files:**
- Create: `services/map-worker/app/validation/__init__.py`
- Create: `services/map-worker/app/validation/result.py`
- Create: `services/map-worker/app/validation/rules_input.py`
- Create: `services/map-worker/tests/test_rules_input.py`

**Interfaces:**
- Produces: `result.py` 的 `Issue` dataclass + `Severity` 枚举 + `ValidationSummary`;`rules_input.py` 的 `run_input_rules(source: dict, features: list) -> list[Issue]`。
- Consumes: `features.parse_source`(Task 3)、约束 7 的快照 source 段形状。

**说明:** INPUT-001/002 是跨对象问题(无 featureId),锚点取点云包围盒中心(规格第 147-149 行)。

- [ ] **Step 1: 写 `result.py`(规则结果数据类)**

```python
"""规则结果数据类:Issue / Severity / ValidationSummary。"""
from dataclasses import dataclass, field
from enum import Enum


class Severity(str, Enum):
    BLOCKING = "BLOCKING"
    WARNING = "WARNING"


@dataclass(frozen=True)
class Issue:
    code: str
    severity: Severity
    message: str
    anchor: tuple[float, float, float]  # (x, y, z)
    feature_id: str | None = None  # 跨对象问题省略


@dataclass
class ValidationSummary:
    blocking_count: int = 0
    warning_count: int = 0
    by_layer: dict[str, int] = field(default_factory=lambda: {"INPUT": 0, "GEO": 0, "TOPO": 0, "BIZ": 0})

    @staticmethod
    def from_issues(issues: list[Issue]) -> "ValidationSummary":
        s = ValidationSummary()
        for i in issues:
            if i.severity == Severity.BLOCKING:
                s.blocking_count += 1
            else:
                s.warning_count += 1
            layer = i.code.split("-")[0]  # GEO-101 → GEO
            if layer in s.by_layer:
                s.by_layer[layer] += 1
        return s
```

- [ ] **Step 2: 写失败测试 `test_rules_input.py`**

```python
"""INPUT-0xx 规则测试。"""
from app.validation.rules_input import run_input_rules
from app.validation.result import Severity


def _source(sha256="abc123", origin=None, srid=4547):
    return {
        "pointCloudAssetId": "22222222-2222-2222-2222-222222222222",
        "pointCloudSha256": sha256,
        "srid": srid,
        "origin": origin or {"x": 0.0, "y": 0.0, "z": 0.0},
    }


def test_input_001_passes_when_sha256_present():
    # source 段含 sha256 与 assetId,应通过(无 issue)
    issues = run_input_rules(_source(), bbox_center=(5.0, 5.0, 1.0))
    assert issues == []


def test_input_001_fails_when_sha256_missing():
    src = _source()
    src["pointCloudSha256"] = ""
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-001" and i.severity == Severity.BLOCKING for i in issues)
    # 跨对象问题:feature_id 为 None
    assert all(i.feature_id is None for i in issues)
    # 锚点为包围盒中心
    issue = next(i for i in issues if i.code == "INPUT-001")
    assert issue.anchor == (5.0, 5.0, 1.0)


def test_input_002_fails_when_origin_missing():
    src = _source()
    src["origin"] = None
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-002" and i.severity == Severity.BLOCKING for i in issues)


def test_input_002_fails_when_srid_missing():
    src = _source()
    src["srid"] = None
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-002" for i in issues)
```

- [ ] **Step 3: 运行测试,确认失败**

```bash
cd services/map-worker && python -m pytest tests/test_rules_input.py -v
```
期望:ImportError。

- [ ] **Step 4: 写实现 `rules_input.py`**

```python
"""INPUT-0xx 输入一致性规则(全部 BLOCKING,规格第 144-149 行)。

跨对象问题(无 featureId),锚点取点云包围盒中心。
"""
from app.validation.result import Issue, Severity


def run_input_rules(source: dict, bbox_center: tuple[float, float, float]) -> list[Issue]:
    """INPUT-001: pointCloudSha256 存在且非空;INPUT-002: srid + origin 存在且非空。"""
    issues: list[Issue] = []
    cx, cy, cz = bbox_center

    sha = source.get("pointCloudSha256")
    if not sha:
        issues.append(Issue(
            code="INPUT-001", severity=Severity.BLOCKING,
            message="草稿绑定的点云资源 sha256 缺失", anchor=(cx, cy, cz)))

    srid = source.get("srid")
    origin = source.get("origin")
    if not srid or not origin:
        issues.append(Issue(
            code="INPUT-002", severity=Severity.BLOCKING,
            message="坐标基准(srid/origin)缺失", anchor=(cx, cy, cz)))

    return issues
```

- [ ] **Step 5: 写空 `__init__.py`**

```python
"""map-worker 校验规则层。"""
```

- [ ] **Step 6: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_rules_input.py -v
```
期望:4 passed。

- [ ] **Step 7: Commit**

```bash
git add services/map-worker/app/validation/
git commit -m "feat(map-worker): INPUT-0xx 规则(输入一致性)"
```

---

## Task 6: rules_geometry.py — GEO-1xx 规则

**Files:**
- Create: `services/map-worker/app/validation/rules_geometry.py`
- Create: `services/map-worker/tests/test_rules_geometry.py`

**Interfaces:**
- Produces: `run_geometry_rules(features: list[ParsedFeature], bbox: dict) -> list[Issue]`。
- Consumes: `ParsedFeature`(Task 3)、`geometry.py`(Task 4)、`config.py` 阈值。

**说明:** GEO-101~106(规格第 153-162 行)。GEO-105 是 WARNING,其余 BLOCKING。GEO-101 顶点数按 featureType 区分(CHANNEL/FACILITY≥2,ZONE≥3)。GEO-104 只对 ZONE(闭合)。

- [ ] **Step 1: 写失败测试 `test_rules_geometry.py`**

```python
"""GEO-1xx 规则测试。"""
from app.features import ParsedFeature
from app.validation.rules_geometry import run_geometry_rules
from app.validation.result import Severity

BBOX = {"minX": -100, "minY": -100, "minZ": 0, "maxX": 100, "maxY": 100, "maxZ": 50}


def _channel(coords):
    # CHANNEL 是 LineString,coordinates 即点列表
    return ParsedFeature("f1", "CHANNEL", "LineString", coords, {})


def _zone(ring):
    # ZONE 是 Polygon,coordinates 必须是 [[外环]](与 features.py 解析形状一致)
    return ParsedFeature("f1", "ZONE", "Polygon", [ring], {})


def test_geo_101_channel_too_few_vertices():
    # CHANNEL 只有 1 个顶点,< 2
    issues = run_geometry_rules([_channel([[0, 0, 0]])], BBOX)
    assert any(i.code == "GEO-101" and i.severity == Severity.BLOCKING for i in issues)


def test_geo_101_channel_ok():
    issues = run_geometry_rules([_channel([[0, 0, 0], [5, 0, 0]])], BBOX)
    assert not any(i.code == "GEO-101" for i in issues)


def test_geo_101_zone_too_few_vertices():
    # ZONE 外环 2 个顶点 < 3
    issues = run_geometry_rules([_zone([[0, 0, 0], [1, 0, 0]])], BBOX)
    assert any(i.code == "GEO-101" for i in issues)


def test_geo_102_adjacent_duplicates():
    coords = [[0, 0, 0], [1, 1, 0], [1, 1, 0], [2, 2, 0]]
    issues = run_geometry_rules([_channel(coords)], BBOX)
    assert any(i.code == "GEO-102" for i in issues)


def test_geo_103_zone_self_intersecting():
    ring = [[0, 0, 0], [10, 10, 0], [10, 0, 0], [0, 10, 0], [0, 0, 0]]
    issues = run_geometry_rules([_zone(ring)], BBOX)
    assert any(i.code == "GEO-103" for i in issues)


def test_geo_104_zone_not_closed():
    ring = [[0, 0, 0], [1, 0, 0], [1, 1, 0]]  # 首尾不一致
    issues = run_geometry_rules([_zone(ring)], BBOX)
    assert any(i.code == "GEO-104" for i in issues)


def test_geo_105_outside_bbox_is_warning():
    # 顶点超出包围盒
    issues = run_geometry_rules([_channel([[0, 0, 0], [200, 0, 0]])], BBOX)
    geo105 = [i for i in issues if i.code == "GEO-105"]
    assert len(geo105) >= 1
    assert all(i.severity == Severity.WARNING for i in geo105)


def test_geo_105_zone_outside_bbox():
    # ZONE 的外环点越界(覆盖 Polygon 路径)
    ring = [[0, 0, 0], [200, 0, 0], [200, 200, 0], [0, 0, 0]]
    issues = run_geometry_rules([_zone(ring)], BBOX)
    geo105 = [i for i in issues if i.code == "GEO-105"]
    assert all(i.severity == Severity.WARNING for i in geo105)
    assert len(geo105) >= 1


def test_geo_106_channel_too_short():
    # CHANNEL 长度 < 1.0m(默认阈值)
    issues = run_geometry_rules([_channel([[0, 0, 0], [0.5, 0, 0]])], BBOX)
    assert any(i.code == "GEO-106" and i.severity == Severity.BLOCKING for i in issues)


def test_clean_channel_no_issues():
    issues = run_geometry_rules([_channel([[0, 0, 0], [10, 0, 0]])], BBOX)
    assert issues == []


def test_clean_zone_no_issues():
    ring = [[0, 0, 0], [10, 0, 0], [10, 10, 0], [0, 0, 0]]
    issues = run_geometry_rules([_zone(ring)], BBOX)
    assert issues == []
```

- [ ] **Step 2: 运行测试,确认失败**

```bash
cd services/map-worker && python -m pytest tests/test_rules_geometry.py -v
```
期望:ImportError。

- [ ] **Step 3: 写实现 `rules_geometry.py`**

```python
"""GEO-1xx 三维几何规则(规格第 153-162 行)。

GEO-101 顶点数达标(CHANNEL/FACILITY≥2,ZONE≥3):BLOCKING
GEO-102 相邻顶点不重复(零长度线段):BLOCKING
GEO-103 ZONE 多边形不自交:BLOCKING
GEO-104 ZONE 闭合:BLOCKING
GEO-105 对象落在点云包围盒范围内:WARNING
GEO-106 CHANNEL 总长度 ≥ 阈值(默认 1.0m):BLOCKING
"""
from app.config import (
    CHANNEL_FACILITY_MIN_VERTICES, ZONE_MIN_VERTICES, CHANNEL_MIN_LENGTH_M,
)
from app.features import ParsedFeature
from app.geometry import (
    points_of, length_m, is_self_intersecting, is_closed,
    has_adjacent_duplicates, is_within_bbox, feature_centroid, segment_midpoint,
)
from app.validation.result import Issue, Severity


def run_geometry_rules(features: list[ParsedFeature], bbox: dict) -> list[Issue]:
    issues: list[Issue] = []

    for f in features:
        # 统一取平坦点列表:Polygon 取外环,LineString/Point 取本身
        pts = points_of(f)
        ft = f.feature_type

        # GEO-101: 顶点数(ZONE 阈值 3,其余 2)
        min_v = ZONE_MIN_VERTICES if ft == "ZONE" else CHANNEL_FACILITY_MIN_VERTICES
        if len(pts) < min_v:
            # 锚点指向 feature 位置:点数不足时 feature_centroid 会调 shapely 构造崩溃
            # (LineString 需≥2 点/Polygon 需≥4 点),改用可用点手算均值
            cx = sum(p[0] for p in pts) / len(pts) if pts else 0.0
            cy = sum(p[1] for p in pts) / len(pts) if pts else 0.0
            cz = sum(p[2] if len(p) > 2 else 0.0 for p in pts) / len(pts) if pts else 0.0
            issues.append(Issue(
                code="GEO-101", severity=Severity.BLOCKING,
                message=f"{ft} 顶点数不足,至少需要 {min_v} 个",
                anchor=(cx, cy, cz), feature_id=f.id))
            continue  # 顶点不足时后续几何规则无意义

        # GEO-102: 相邻重复顶点(零长度线段)
        if has_adjacent_duplicates(pts):
            dup_idx = next(i for i, (a, b) in enumerate(zip(pts, pts[1:])) if a == b)
            mx, my, mz = segment_midpoint(pts[dup_idx], pts[dup_idx + 1])
            issues.append(Issue(
                code="GEO-102", severity=Severity.BLOCKING,
                message=f"{ft} 存在零长度线段(相邻顶点重复)",
                anchor=(mx, my, mz), feature_id=f.id))

        # GEO-103 / GEO-104: 仅 ZONE(Polygon 外环即 pts)
        if ft == "ZONE":
            if is_self_intersecting(pts):
                # 自交点近似取质心(精确交点计算成本高,MVP 取质心)
                cx, cy, cz = feature_centroid(f)
                issues.append(Issue(
                    code="GEO-103", severity=Severity.BLOCKING,
                    message="ZONE 多边形自交", anchor=(cx, cy, cz), feature_id=f.id))
            if not is_closed(pts):
                issues.append(Issue(
                    code="GEO-104", severity=Severity.BLOCKING,
                    message="ZONE 未闭合(首尾点不一致)",
                    anchor=tuple(pts[0]), feature_id=f.id))

        # GEO-105: 包围盒(WARNING,逐点判)
        for c in pts:
            if not is_within_bbox(c, bbox):
                issues.append(Issue(
                    code="GEO-105", severity=Severity.WARNING,
                    message=f"顶点越出点云包围盒: {c[:2]}",
                    anchor=tuple(c), feature_id=f.id))

        # GEO-106: CHANNEL 最小长度
        if ft == "CHANNEL" and length_m(pts) < CHANNEL_MIN_LENGTH_M:
            cx, cy, cz = feature_centroid(f)
            issues.append(Issue(
                code="GEO-106", severity=Severity.BLOCKING,
                message=f"CHANNEL 总长度 < {CHANNEL_MIN_LENGTH_M}m",
                anchor=(cx, cy, cz), feature_id=f.id))

    return issues
```

- [ ] **Step 4: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_rules_geometry.py -v
```
期望:11 passed。

- [ ] **Step 5: Commit**

```bash
git add services/map-worker/app/validation/rules_geometry.py services/map-worker/tests/test_rules_geometry.py
git commit -m "feat(map-worker): GEO-1xx 规则(三维几何)"
```

---

## Task 7: runner.py + main.py 真实 `/internal/validate`

**Files:**
- Create: `services/map-worker/app/validation/runner.py`
- Create: `services/map-worker/tests/test_runner.py`
- Modify: `services/map-worker/app/main.py`
- Modify: `services/map-worker/tests/test_api.py`(新建端到端测试)

**Interfaces:**
- Produces: `runner.run_validation(snapshot_content: str, point_cloud_meta) -> ValidateResponse`。编排 INPUT→GEO→聚合 summary,返回契约响应。
- Consumes: `parse_source`/`parse_features`(Task 3)、`run_input_rules`(Task 5)、`run_geometry_rules`(Task 6)、`result.py`(Task 5)、`models.py`(Task 1)。

**说明:** runner 是唯一编排入口。TOPO/BIZ 规则(M2-3)将来在此追加。main.py 的 `/internal/validate` 从占位换为真实调用。失败语义:worker 内部抛异常 → HTTP 500(见内部契约"响应(500)"),由 FastAPI 异常处理。

- [ ] **Step 1: 写失败测试 `test_runner.py`**

```python
"""runner 编排测试:INPUT→GEO→聚合。"""
import json

from app.validation.runner import run_validation
from app.models import PointCloudMeta, Origin, BoundingBox

META = PointCloudMeta(
    srid=4547, origin=Origin(x=0.0, y=0.0, z=0.0), sha256="abc123",
    bounding_box=BoundingBox(minX=-100, minY=-100, minZ=0, maxX=100, maxY=100, maxZ=50),
)


def _snap(features=None, sha256="abc123", origin=None):
    origin = origin or {"x": 0.0, "y": 0.0, "z": 0.0}
    return json.dumps({
        "schemaVersion": "1.0",
        "revisionId": "11111111-1111-1111-1111-111111111111",
        "source": {"pointCloudAssetId": "a", "pointCloudSha256": sha256, "srid": 4547, "origin": origin},
        "features": features or [],
        "relations": [],
    }, sort_keys=True)


def test_clean_snapshot_no_issues():
    # 干净的 CHANNEL,无问题
    snap = _snap(features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
        "properties": {},
    }])
    resp = run_validation(snap, META)
    assert resp.issues == []
    assert resp.summary.blocking_count == 0


def test_input_001_propagates():
    # sha256 缺失 → INPUT-001 BLOCKING,汇总正确
    snap = _snap(sha256="")
    resp = run_validation(snap, META)
    assert any(i.code == "INPUT-001" for i in resp.issues)
    assert resp.summary.blocking_count == 1
    assert resp.summary.by_layer["INPUT"] == 1


def test_geo_106_propagates_with_feature_id():
    # CHANNEL 过短 → GEO-106,带 featureId
    snap = _snap(features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [0.5, 0, 0]]},
        "properties": {},
    }])
    resp = run_validation(snap, META)
    geo106 = [i for i in resp.issues if i.code == "GEO-106"]
    assert len(geo106) == 1
    assert geo106[0].feature_id == "f1"
    assert resp.summary.by_layer["GEO"] == 1


def test_multiple_issues_aggregated():
    # INPUT-001 + GEO-106 同时出现
    snap = _snap(sha256="", features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [0.5, 0, 0]]},
        "properties": {},
    }])
    resp = run_validation(snap, META)
    assert resp.summary.blocking_count == 2
    assert resp.summary.by_layer["INPUT"] == 1
    assert resp.summary.by_layer["GEO"] == 1


def test_input_anchor_is_bbox_center():
    # INPUT-001 锚点 = 包围盒中心 ((minX+maxX)/2, (minY+maxY)/2, (minZ+maxZ)/2)
    snap = _snap(sha256="")
    resp = run_validation(snap, META)
    issue = next(i for i in resp.issues if i.code == "INPUT-001")
    assert issue.anchor.x == 0.0  # (-100+100)/2
    assert issue.anchor.y == 0.0  # (-100+100)/2
    assert issue.anchor.z == 25.0  # (0+50)/2
```

- [ ] **Step 2: 运行测试,确认失败**

```bash
cd services/map-worker && python -m pytest tests/test_runner.py -v
```
期望:ImportError。

- [ ] **Step 3: 写实现 `runner.py`**

```python
"""规则编排入口:解析快照 → 跑 INPUT/GEO → 聚合 → 返回契约响应。

M2-2 只接 INPUT/GEO。M2-3 在此追加 TOPO/BIZ。
worker 无状态、不连库(约束 9):所有判定输入来自 snapshot_content + point_cloud_meta。
"""
from app.features import parse_source, parse_features
from app.models import (
    PointCloudMeta, ValidateResponse, ValidationIssueModel, IssueAnchor,
    ValidationSummaryModel,
)
from app.validation.rules_input import run_input_rules
from app.validation.rules_geometry import run_geometry_rules
from app.validation.result import ValidationSummary, Issue


def _bbox_center(meta: PointCloudMeta) -> tuple[float, float, float]:
    bb = meta.bounding_box
    return ((bb.min_x + bb.max_x) / 2, (bb.min_y + bb.max_y) / 2, (bb.min_z + bb.max_z) / 2)


def _to_model(issue: Issue) -> ValidationIssueModel:
    return ValidationIssueModel(
        code=issue.code,
        severity=issue.severity.value,
        message=issue.message,
        feature_id=issue.feature_id,
        anchor=IssueAnchor(x=issue.anchor[0], y=issue.anchor[1], z=issue.anchor[2]),
    )


def run_validation(snapshot_content: str, point_cloud_meta: PointCloudMeta) -> ValidateResponse:
    source = parse_source(snapshot_content)
    features = parse_features(snapshot_content)
    bb = point_cloud_meta.bounding_box
    # geometry.is_within_bbox 按 minX/maxX 键读;pydantic 字段是 min_x,这里映射一次
    bbox = {
        "minX": bb.min_x, "minY": bb.min_y, "minZ": bb.min_z,
        "maxX": bb.max_x, "maxY": bb.max_y, "maxZ": bb.max_z,
    }

    issues: list[Issue] = []
    issues += run_input_rules(source, _bbox_center(point_cloud_meta))
    issues += run_geometry_rules(features, bbox)

    s = ValidationSummary.from_issues(issues)
    return ValidateResponse(
        issues=[_to_model(i) for i in issues],
        summary=ValidationSummaryModel(
            blocking_count=s.blocking_count, warning_count=s.warning_count,
            by_layer=dict(s.by_layer),
        ),
    )
```

- [ ] **Step 4: 运行测试,确认通过**

```bash
cd services/map-worker && python -m pytest tests/test_runner.py -v
```
期望:5 passed。

- [ ] **Step 5: 改 `main.py` 接真实 runner(含 500 异常映射)**

```python
"""map-worker FastAPI 入口。

模式沿用 asset-worker(M0-3):无状态、不连数据库、内部端点无鉴权(约束 9)。
快照 JSON 解析失败 → 400;worker 内部异常 → 500(见内部契约"响应(400/500)")。
"""
import logging

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from app.config import METERS_PER_DEGREE_LAT  # noqa: F401  (约束 1:反算实现在此模块树)
from app.models import (
    ValidateRequest, ValidateResponse, PointCloudMeta,
)
from app.validation.runner import run_validation

logger = logging.getLogger("map-worker")


def create_app() -> FastAPI:
    app = FastAPI(title="map-worker")

    @app.get("/health")
    async def health() -> dict:
        return {"status": "UP"}

    @app.exception_handler(ValueError)
    async def bad_snapshot(_request: Request, exc: ValueError):
        # 快照 JSON 解析失败(快照是 studio-api 冻结的,解析失败=bug)→ 400
        logger.warning("快照解析失败: %s", exc)
        return JSONResponse(status_code=400, content={"code": "BAD_SNAPSHOT", "message": str(exc)})

    @app.post("/internal/validate", response_model=ValidateResponse)
    async def validate(req: ValidateRequest) -> ValidateResponse:
        # worker 内部未捕获异常由 FastAPI 默认 → 500
        return run_validation(req.snapshot_content, req.point_cloud_meta)

    return app


app = create_app()
```

- [ ] **Step 6: 写 `test_api.py` 端到端(TestClient)**

```python
"""FastAPI TestClient 端到端:/health 与 /internal/validate。"""
import json

from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def test_health():
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "UP"}


def test_validate_clean():
    snap = json.dumps({
        "schemaVersion": "1.0", "revisionId": "r",
        "source": {"pointCloudAssetId": "a", "pointCloudSha256": "abc",
                    "srid": 4547, "origin": {"x": 0, "y": 0, "z": 0}},
        "features": [{
            "id": "f1", "featureType": "CHANNEL",
            "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
            "properties": {},
        }], "relations": [],
    }, sort_keys=True)
    body = {"snapshotId": "s", "snapshotContent": snap,
            "pointCloudMeta": {"srid": 4547, "origin": {"x": 0, "y": 0, "z": 0},
                               "sha256": "abc",
                               "boundingBox": {"minX": -100, "minY": -100, "minZ": 0,
                                               "maxX": 100, "maxY": 100, "maxZ": 50}}}
    r = client.post("/internal/validate", json=body)
    assert r.status_code == 200
    data = r.json()
    assert data["issues"] == []
    assert data["summary"]["blockingCount"] == 0


def test_validate_bad_snapshot_returns_400():
    body = {"snapshotId": "s", "snapshotContent": "not json",
            "pointCloudMeta": {"srid": 4547, "origin": {"x": 0, "y": 0, "z": 0},
                               "sha256": "abc",
                               "boundingBox": {"minX": 0, "minY": 0, "minZ": 0,
                                               "maxX": 1, "maxY": 1, "maxZ": 1}}}
    r = client.post("/internal/validate", json=body)
    assert r.status_code == 400
```

- [ ] **Step 7: 运行全部测试**

```bash
cd services/map-worker && python -m pytest -v
```
期望:全部通过(coordinates 4 + features 6 + geometry 15 + rules_input 4 + rules_geometry 11 + runner 5 + api 3 = 48)。

- [ ] **Step 8: Commit**

```bash
git add services/map-worker/app/validation/runner.py services/map-worker/app/main.py services/map-worker/tests/test_runner.py services/map-worker/tests/test_api.py
git commit -m "feat(map-worker): runner 规则编排 + 真实 /internal/validate 端点"
```

---

## Task 8: ManifestService 抽取(从 ManifestController 提取 manifest 读取,DRY)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestService.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/ManifestServiceTest.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestController.java`

**Interfaces:**
- Produces: `ManifestService.readManifest(String manifestUri) -> PointCloudManifest`(从 MinIO 读 manifest.json 反序列化,**不做 URI 预签名**)。读取失败统一抛 `ApiException(INTERNAL_ERROR, 500)`。
- Consumes: `MinioClient`、`objectMapper`、`bucket`(原 ManifestController 内联逻辑,见 `ManifestController.java:104-136`)。

**说明:** 包围盒(boundingBox)存在 manifest.json 里,PointCloudAssetEntity 无此字段(Explore 核实)。校验路径(Task 10)需要包围盒,必须读 manifest。ManifestController 现在内联读 MinIO;校验路径也要读同一份 → 真实重复。抽出 `ManifestService` 复用(DRY,见 coding-style.md)。ManifestController 委托后行为保持,现有 `ManifestSuccessPathIntegrationTest` 必须仍通过。

- [ ] **Step 1: 写失败测试 `ManifestServiceTest.java`**

```java
package com.hdmapstudio.studioapi.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;

class ManifestServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MinioClient minio = mock(MinioClient.class);
    private final ManifestService service = new ManifestService(minio, "bucket", objectMapper);

    @Test
    void readManifest_returnsDeserializedManifest() throws Exception {
        // manifest.json 最小合法形状:boudingBox 6 元素
        String json = """
            {"boundingBox":[-1,-2,0,1,2,5],"potree":{"metadataUri":"s3://b/m.json"}}
            """;
        when(minio.getObject(any(GetObjectArgs.class)))
                .thenReturn(new GetObjectResponse(
                        null, null, null, 0, new ByteArrayInputStream(json.getBytes())));

        PointCloudManifest m = service.readManifest("s3://bucket/manifest.json");

        assertThat(m.getBoundingBox()).hasSize(6);
        // 不预签名:metadataUri 原样
        assertThat(m.getPotree().getMetadataUri()).isEqualTo("s3://b/m.json");
    }

    @Test
    void readManifest_mapsMinioErrorToInternalError() throws Exception {
        // MinIO 不可达/对象缺失 → ApiException(INTERNAL_ERROR),不穿透
        when(minio.getObject(any(GetObjectArgs.class)))
                .thenThrow(new io.minio.errors.MinioException("not found"));

        assertThatThrownBy(() -> service.readManifest("s3://bucket/manifest.json"))
                .isInstanceOf(ApiException.class);
    }
}
```

- [ ] **Step 2: 运行测试,确认失败**

```bash
cd services/studio-api && ./mvnw -q test -Dtest=ManifestServiceTest
```
期望:编译失败(ManifestService 不存在)。

- [ ] **Step 3: 写实现 `ManifestService.java`**

```java
package com.hdmapstudio.studioapi.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 从 MinIO 读取 manifest.json 并反序列化(M2-2 抽取)。
 *
 * <p>原 ManifestController 内联读 MinIO 的逻辑抽出至此,供 manifest 端点
 * 与校验路径(Task 10 取包围盒)复用。本类<b>不做 URI 预签名</b>——
 * 预签名是 API 响应的展示职责,留在 ManifestController。
 *
 * <p>读取失败(MinIO 不可达/对象缺失/解析失败/URI 畸形)统一映射为
 * {@code ApiException(INTERNAL_ERROR, 500)};调用方据语义处理
 * (manifest 端点 → 500;校验路径 → 视为 FAILED,见 Task 10)。
 */
@Service
public class ManifestService {

    private static final Logger log = LoggerFactory.getLogger(ManifestService.class);

    private final MinioClient minioClient;
    private final String bucket;
    private final ObjectMapper objectMapper;

    public ManifestService(MinioClient minioClient, String bucket, ObjectMapper objectMapper) {
        this.minioClient = minioClient;
        this.bucket = bucket;
        this.objectMapper = objectMapper;
    }

    /** 读取并反序列化 manifest。manifestUri 形如 {@code s3://{bucket}/{key}}。 */
    public PointCloudManifest readManifest(String manifestUri) {
        try {
            String manifestKey = objectKeyFromUri(manifestUri);
            byte[] manifestBytes;
            try (var stream = minioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
                manifestBytes = stream.readAllBytes();
            }
            return objectMapper.readValue(manifestBytes, PointCloudManifest.class);
        } catch (io.minio.errors.MinioException | GeneralSecurityException
                | IOException | IllegalArgumentException | NullPointerException e) {
            // 统一映射为 INTERNAL_ERROR:异常详情(bucket/key/endpoint)只记日志,不透传客户端
            log.error("读取 manifest 失败 uri={}", manifestUri, e);
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "读取 manifest 失败");
        }
    }

    /** 约定:asset-worker 写入的 URI 形如 s3://{bucket}/{key},这里只取 key 部分。 */
    private String objectKeyFromUri(String uri) {
        String path;
        try {
            path = new java.net.URI(uri).getPath();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("manifest URI 畸形: " + uri, e);
        }
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("manifest URI 无路径: " + uri);
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
```

- [ ] **Step 4: 改 `ManifestController.getManifest` 委托给 ManifestService**

将 `ManifestController.java:104-136` 的 try 块替换为:

```java
        try {
            PointCloudManifest manifest = manifestService.readManifest(asset.getManifestUri());

            var potree = manifest.getPotree();
            potree.setMetadataUri(presignedUrl(potree.getMetadataUri()));
            potree.setOctreeUri(presignedUrl(potree.getOctreeUri()));
            potree.setHierarchyUri(presignedUrl(potree.getHierarchyUri()));
            if (manifest.getRawPointsUri() != null) {
                manifest.setRawPointsUri(presignedUrl(manifest.getRawPointsUri()));
            }
            return manifest;
        } catch (ApiException e) {
            // ManifestService 已映射为 INTERNAL_ERROR,重新抛出保持 500 行为
            throw e;
        }
```

在 ManifestController 构造函数注入 `ManifestService`(与现有 `internalMinioClient`/`bucket`/`objectMapper` 共存;若 `internalMinioClient`/`bucket`/`objectMapper` 不再被 Controller 直接使用,移除以避免未用字段——预签名仍需 `presignedUrl`,其内部用 minioClient + bucket,故保留)。

- [ ] **Step 5: 运行测试,确认通过 + 回归**

```bash
cd services/studio-api && ./mvnw -q test -Dtest=ManifestServiceTest,ManifestSuccessPathIntegrationTest
```
期望:ManifestServiceTest 2 passed;ManifestSuccessPathIntegrationTest 仍绿(行为保持)。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestService.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestController.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/ManifestServiceTest.java
git commit -m "refactor(studio-api): 抽取 ManifestService 复用 manifest 读取(DRY)"
```

---

## Task 9: MapWorkerClient + 配置 + DTO + HTTP 错误映射

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerClient.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerConfig.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerCallException.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerRequest.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerResponse.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java`

**Interfaces:**
- Produces: `MapWorkerClient.validate(MapWorkerRequest) -> MapWorkerResponse`(同步 HTTP,POST /internal/validate);4xx/5xx/超时 → `MapWorkerCallException`(约束 6 → FAILED)。`MapWorkerConfig` 提供 `RestClient` bean(base-url + 超时,从 `map-worker.base-url`/`map-worker.timeout-ms` 注入)。
- Consumes: Spring Boot 3.3 `RestClient`(无 Java HTTP 客户端先例,从零建)、`TraceIdFilter` 的 MDC `traceId`(约束 10 透传)。

**说明:** 不用 MockWebServer(无先例,需加依赖),用 spring-boot-starter-test 自带的 `MockRestServiceServer`。MapWorkerClient 只接收一个预构建的 `RestClient`(构造注入),超时在 `MapWorkerConfig` 的 bean 里配;测试构造 mock 支撑的 RestClient 注入,**不经 Spring 上下文**,快且隔离。traceId 从 MDC 取作 `X-Trace-Id` 头发出(约束 10;asset-worker 未实现,M2-2 补上)。

- [ ] **Step 1: 写 DTO `MapWorkerRequest.java` / `MapWorkerResponse.java`(内部契约 Java 侧,camelCase)**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/validate 请求(见计划"内部契约"节,不进 openapi 生成)。 */
public record MapWorkerRequest(
        UUID snapshotId,
        String snapshotContent,
        PointCloudMeta pointCloudMeta) {

    public record PointCloudMeta(int srid, Origin origin, String sha256, BoundingBox boundingBox) {}
    public record Origin(double x, double y, double z) {}
    public record BoundingBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}
}
```

```java
package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/validate 响应(见计划"内部契约"节)。 */
public record MapWorkerResponse(List<Issue> issues, Summary summary) {

    public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {}
    public record Anchor(double x, double y, double z) {}
    public record Summary(int blockingCount, int warningCount, java.util.Map<String, Integer> byLayer) {}

    /** 是否存在任意 BLOCKING(决定终态 BLOCKED 还是 PASSED)。 */
    public boolean hasBlocking() {
        return issues != null && issues.stream().anyMatch(i -> "BLOCKING".equals(i.severity()));
    }
}
```

- [ ] **Step 2: 写异常 `MapWorkerCallException.java`**

```java
package com.hdmapstudio.studioapi.validation;

/** map-worker 调用失败(4xx/5xx/超时/不可达)。约束 6:一律映射为 ValidationRun.status=FAILED(系统故障)。 */
public class MapWorkerCallException extends RuntimeException {
    public MapWorkerCallException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

- [ ] **Step 3: 写配置 `MapWorkerConfig.java`(RestClient bean + 超时)**

```java
package com.hdmapstudio.studioapi.validation;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** map-worker HTTP 客户端配置(base-url + 超时,从 application.yml 注入)。 */
@Configuration
public class MapWorkerConfig {

    @Bean
    public RestClient mapWorkerRestClient(
            RestClient.Builder builder,
            @Value("${map-worker.base-url}") String baseUrl,
            @Value("${map-worker.timeout-ms:30000}") long timeoutMs) {
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.defaults()
                .withConnectTimeout(Duration.ofMillis(timeoutMs))
                .withReadTimeout(Duration.ofMillis(timeoutMs));
        return builder
                .baseUrl(baseUrl)
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .build();
    }
}
```

- [ ] **Step 4: 写失败测试 `MapWorkerClientTest.java`(MockRestServiceServer,不经 Spring)**

```java
package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class MapWorkerClientTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    // 不设超时 requestFactory:MockRestServiceServer 已绑入 builder 的 requestFactory,
    // 若再 .requestFactory(...) 会覆盖 mock。生产超时在 MapWorkerConfig 配,单测不验超时(避免 flaky)。
    private final MapWorkerClient client = new MapWorkerClient(builder.baseUrl("http://map-worker").build());

    private MapWorkerRequest sampleRequest() {
        var meta = new MapWorkerRequest.PointCloudMeta(
                4547, new MapWorkerRequest.Origin(0, 0, 0), "abc123",
                new MapWorkerRequest.BoundingBox(-100, -100, 0, 100, 100, 50));
        return new MapWorkerRequest(UUID.randomUUID(), "{}", meta);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void validate_returnsResponseOnSuccess() {
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withSuccess(
                        "{\"issues\":[],\"summary\":{\"blockingCount\":0,\"warningCount\":0,\"byLayer\":{\"INPUT\":0,\"GEO\":0,\"TOPO\":0,\"BIZ\":0}}}",
                        MediaType.APPLICATION_JSON));

        MapWorkerResponse resp = client.validate(sampleRequest());

        assertThat(resp.issues()).isEmpty();
        assertThat(resp.summary().blockingCount()).isZero();
    }

    @Test
    void validate_propagatesTraceIdHeaderFromMdc() {
        MDC.put("traceId", "trace-xyz");
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andExpect(header("X-Trace-Id", "trace-xyz"))  // 透传(约束 10)
                .andRespond(withSuccess(
                        "{\"issues\":[],\"summary\":{\"blockingCount\":0,\"warningCount\":0,\"byLayer\":{\"INPUT\":0,\"GEO\":0,\"TOPO\":0,\"BIZ\":0}}}",
                        MediaType.APPLICATION_JSON));
        client.validate(sampleRequest());
    }

    @Test
    void validate_mapsServerErrorToCallException() {
        // worker 500 → MapWorkerCallException(→ 终态 FAILED,约束 6)
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withServerError().body("{\"code\":\"INTERNAL_ERROR\"}"));
        assertThatThrownBy(() -> client.validate(sampleRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }

    @Test
    void validate_mapsBadRequestToCallException() {
        // worker 400(快照解析失败)→ MapWorkerCallException(→ FAILED)
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withBadRequest().body("{\"code\":\"BAD_SNAPSHOT\"}"));
        assertThatThrownBy(() -> client.validate(sampleRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }
}
```

- [ ] **Step 5: 运行测试,确认失败**

```bash
cd services/studio-api && ./mvnw -q test -Dtest=MapWorkerClientTest
```
期望:编译失败(MapWorkerClient 不存在)。

- [ ] **Step 6: 写实现 `MapWorkerClient.java`**

```java
package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.slf4j.MDC;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Java 侧同步调用 map-worker 的 HTTP 客户端(M2-2 新建,无先例)。
 *
 * <p>约束 10(traceId 透传):从 {@link org.slf4j.MDC} 取 traceId(TraceIdFilter 已写入)
 * 作为 X-Trace-Id 请求头发出;缺失则生成,保证 worker 端日志可关联。
 * <p>约束 6(FAILED 语义):4xx/5xx/超时/不可达一律抛 {@link MapWorkerCallException},
 * 由 ValidationService 映射为 ValidationRun.status=FAILED。
 */
@Component
public class MapWorkerClient {

    private static final Logger log = LoggerFactory.getLogger(MapWorkerClient.class);

    private final RestClient restClient;

    public MapWorkerClient(RestClient mapWorkerRestClient) {
        this.restClient = mapWorkerRestClient;
    }

    public MapWorkerResponse validate(MapWorkerRequest request) {
        String traceId = MDC.get("traceId");
        String header = (traceId == null || traceId.isBlank())
                ? UUID.randomUUID().toString() : traceId;
        try {
            return restClient.post()
                    .uri("/internal/validate")
                    .header("X-Trace-Id", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(MapWorkerResponse.class);
        } catch (HttpServerErrorException | HttpClientErrorException e) {
            // worker 返回非 2xx(系统故障:快照解析失败/worker 内部异常)
            log.warn("map-worker 返回非 2xx traceId={} status={}", header, e.getStatusCode());
            throw new MapWorkerCallException("map-worker 返回 " + e.getStatusCode(), e);
        } catch (ResourceAccessException e) {
            // 连接失败/超时/不可达
            log.warn("map-worker 不可达或超时 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 不可达或超时", e);
        }
    }
}
```

**注入接线:** `MapWorkerClient` 是 `@Component`,构造注入 `RestClient`。但容器里有多个 RestClient 可能性?当前仅 MapWorkerConfig 注册一个 `RestClient` bean,直接注入即可;若后续有多个,用 `@Qualifier("mapWorkerRestClient")`。本任务单 bean,不加限定符。

- [ ] **Step 7: 运行测试,确认通过**

```bash
cd services/studio-api && ./mvnw -q test -Dtest=MapWorkerClientTest
```
期望:4 passed。

- [ ] **Step 8: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorker*.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java
git commit -m "feat(studio-api): MapWorkerClient 同步调用 map-worker + 错误映射/traceId 透传"
```

---

## Task 10: ValidationService 终态推进(拆分事务边界 + 同步调 worker + 回写 PASSED/BLOCKED/FAILED)

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationController.java`

**Interfaces:**
- Produces:`ValidationService.runToCompletion(UUID runId) -> ValidationRun`(非事务编排:取快照+资产 manifest 包围盒 → 调 `MapWorkerClient.validate` → `TransactionTemplate` 内写终态)。`startValidation` 不变(TX1:冻结+RUNNING,已由 M2-1 实现)。
- Consumes:`MapWorkerClient`(Task 9)、`ManifestService`(Task 8)、`PlatformTransactionManager`(Spring Boot Data JDBC 自动配置)、`assetService`(已注入)、`objectMapper`(已注入)、约束 7(快照 source 段自洽)。

**说明:** 约束 8(事务边界):`startValidation` 是 `@Transactional`(TX1:冻结+RUNNING,提交后才发 HTTP)。`runToCompletion` **非事务**,在 TX1 提交后执行:取上下文 → 调 worker → 用 `TransactionTemplate` 开 TX2 原子写终态(run 状态/issues/summary)。不用 `@Transactional` 自调用(同 bean 内 `this.finalize(...)` 不走代理,TX 不生效),故用编程式 `TransactionTemplate`(PlatformTransactionManager 自动配置,无需额外 bean)。

约束 6(两 FAILED 语义):worker 正常返回 BLOCKING issue → `BLOCKED`;worker 调用异常/manifest 读取失败/超时 → `FAILED`。`runToCompletion` 捕获任何异常 → `finalizeAsFailed`。

- [ ] **Step 1: 改 `ValidationController.startValidation` 编排 TX1 + worker + TX2**

```java
    @PostMapping("/map-sessions/{sessionId}/revision/validate")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public ValidationRun startValidation(@PathVariable UUID sessionId) {
        // TX1:冻结快照 + 建 RUNNING run(M2-1 已实现),提交后才发 HTTP(约束 8)
        var running = validationService.startValidation(sessionId);
        // 非事务编排:取上下文 → 调 worker → TX2 写终态
        return validationService.runToCompletion(running.getId());
    }
```

(原来 Controller 直接 `return validationService.startValidation(sessionId)`,改为两步。)

- [ ] **Step 2: 给 `ValidationService` 增加依赖注入(MapWorkerClient / ManifestService / PlatformTransactionManager)**

构造函数新增三个参数并保存字段:

```java
    private final MapWorkerClient mapWorkerClient;
    private final ManifestService manifestService;
    private final TransactionTemplate txTemplate;

    public ValidationService(
            SessionService sessionService,
            RevisionService revisionService,
            FeatureService featureService,
            AssetService assetService,
            SnapshotSerializer snapshotSerializer,
            RevisionSnapshotRepository snapshotRepository,
            ValidationRunRepository runRepository,
            ValidationIssueRepository issueRepository,
            ObjectMapper objectMapper,
            MapWorkerClient mapWorkerClient,
            ManifestService manifestService,
            org.springframework.transaction.PlatformTransactionManager txManager) {
        // ... 原有赋值 ...
        this.mapWorkerClient = mapWorkerClient;
        this.manifestService = manifestService;
        this.txTemplate = new TransactionTemplate(txManager);
    }
```

- [ ] **Step 3: 写失败测试(此步先空跑——编排逻辑在集成测试 Task 11 验证,本任务无独立单测)**

本任务的编排逻辑(`runToCompletion`)依赖多协作方(repos + MapWorkerClient + ManifestService),单测需大量 mock、收益低。编排正确性由 Task 11 集成测试覆盖(`@MockBean MapWorkerClient` + `@MockBean ManifestService`)。本任务以"编译通过 + 现有测试不回归"为门禁。

- [ ] **Step 4: 写实现 `runToCompletion` + 上下文加载 + 终态回写**

在 `ValidationService` 增加:

```java
    private static final String STATUS_PASSED = "PASSED";
    private static final String STATUS_BLOCKED = "BLOCKED";
    private static final String STATUS_FAILED = "FAILED";

    /**
     * 推进校验运行到终态(约束 8:在 startValidation 的 TX1 提交后执行,自身非事务)。
     *
     * <p>取快照内容 + 资产 manifest 包围盒 → 调 map-worker → TX2 原子写终态。
     * 任何异常(worker 超时/manifest 读取失败)→ FAILED(约束 6)。
     */
    public ValidationRun runToCompletion(UUID runId) {
        MapWorkerRequest request;
        try {
            request = buildWorkerRequest(runId);  // 取快照 + manifest 包围盒,可能抛
        } catch (Exception e) {
            // 上下文加载失败(manifest 未就绪/不可读)→ FAILED
            return finalizeAsFailed(runId, "上下文加载失败: " + e.getMessage());
        }

        MapWorkerResponse resp;
        try {
            resp = mapWorkerClient.validate(request);  // 同步 HTTP,traceId 透传
        } catch (MapWorkerCallException e) {
            // worker 4xx/5xx/超时 → FAILED(约束 6)
            return finalizeAsFailed(runId, "map-worker 调用失败: " + e.getMessage());
        }

        // worker 正常返回:有 BLOCKING → BLOCKED,否则 PASSED
        String status = resp.hasBlocking() ? STATUS_BLOCKED : STATUS_PASSED;
        return finalizeValidationRun(runId, status, resp);
    }

    /** 组装 worker 请求:快照 content(自洽,含 source 段)+ 资产 manifest 包围盒。 */
    private MapWorkerRequest buildWorkerRequest(UUID runId) throws Exception {
        ValidationRunEntity run = runRepository.findById(runId).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "校验运行不存在"));
        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));

        // 快照自洽(约束 7):source 段含 assetId/sha256/srid/origin,直接解析
        var root = objectMapper.readTree(snapshot.getContent());
        var source = root.get("source");
        UUID assetId = UUID.fromString(source.get("pointCloudAssetId").asText());

        // 包围盒在 manifest(MinIO),不在资产表;manifestUri 在资产上
        var asset = assetService.getAssetOrThrow(assetId);
        if (asset.getManifestUri() == null) {
            throw new IllegalStateException("manifest 尚未生成,无法取包围盒");
        }
        var manifest = manifestService.readManifest(asset.getManifestUri());
        var bbox = manifest.getBoundingBox();  // [minX,minY,minZ,maxX,maxY,maxZ]
        if (bbox == null || bbox.size() < 6) {
            throw new IllegalStateException("manifest 缺少 boundingBox");
        }
        var origin = source.get("origin");
        var meta = new MapWorkerRequest.PointCloudMeta(
                source.get("srid").asInt(),
                new MapWorkerRequest.Origin(
                        origin.get("x").asDouble(), origin.get("y").asDouble(), origin.get("z").asDouble()),
                source.get("pointCloudSha256").asText(),
                new MapWorkerRequest.BoundingBox(
                        bbox.get(0).doubleValue(), bbox.get(1).doubleValue(), bbox.get(2).doubleValue(),
                        bbox.get(3).doubleValue(), bbox.get(4).doubleValue(), bbox.get(5).doubleValue()));
        return new MapWorkerRequest(snapshot.getId(), snapshot.getContent(), meta);
    }

    /** TX2:写正常终态(PASSED/BLOCKED)+ issues + summary,原子。 */
    private ValidationRun finalizeValidationRun(UUID runId, String status, MapWorkerResponse resp) {
        return txTemplate.execute(tx -> {
            ValidationRunEntity run = runRepository.findById(runId).orElseThrow();
            run.setStatus(status);
            run.setFinishedAt(Instant.now());
            run.setSummary(writeSummary(resp.summary(), resp.hasBlocking()));
            runRepository.save(run);

            // 落 issues(软删除/审计靠 issues 表;此处批量插入)
            var entities = resp.issues() == null ? java.util.List.<MapWorkerResponse.Issue>of()
                    : resp.issues();
            issueRepository.saveAll(entities.stream().map(i -> toEntity(runId, i)).toList());
            return getValidationRunOrThrow(runId);  // 返回最新 run(含 summary/issues 可后续查)
        });
    }

    /** TX2:写 FAILED(系统故障)+ 零 summary,原子。issues 不落(FAILED 无业务结论)。 */
    private ValidationRun finalizeAsFailed(UUID runId, String reason) {
        // reason 只记日志,不进 summary(契约 ValidationSummary 无 message 字段)
        // 约束 6:FAILED = 系统故障,用户重试;status=FAILED 即足够信号
        return txTemplate.execute(tx -> {
            ValidationRunEntity run = runRepository.findById(runId).orElseThrow();
            run.setStatus(STATUS_FAILED);
            run.setFinishedAt(Instant.now());
            run.setSummary(emptySummary());
            runRepository.save(run);
            return getValidationRunOrThrow(runId);
        });
    }

    private ValidationIssueEntity toEntity(UUID runId, MapWorkerResponse.Issue i) {
        ValidationIssueEntity e = new ValidationIssueEntity();
        e.setId(UUID.randomUUID());
        e.setValidationRunId(runId);
        e.setCode(i.code());
        e.setSeverity(i.severity());
        e.setMessage(i.message());
        e.setFeatureId(i.featureId());
        var a = i.anchor();
        e.setAnchorX(a.x());
        e.setAnchorY(a.y());
        e.setAnchorZ(a.z());
        return e;
    }

    /** summary JSON 必须可被 readSummary 反序列化回契约 ValidationSummary(camelCase 字段)。 */
    private String writeSummary(MapWorkerResponse.Summary s, boolean hasBlocking) {
        try {
            var summary = new com.hdmapstudio.studioapi.contracts.ValidationSummary();
            summary.setBlockingCount(s != null ? s.blockingCount() : 0);
            summary.setWarningCount(s != null ? s.warningCount() : 0);
            summary.setByLayer(s != null ? s.byLayer() : java.util.Map.of());
            return objectMapper.writeValueAsString(summary);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "摘要序列化失败");
        }
    }

    private String emptySummary() {
        try {
            var summary = new com.hdmapstudio.studioapi.contracts.ValidationSummary();
            summary.setBlockingCount(0);
            summary.setWarningCount(0);
            summary.setByLayer(java.util.Map.of());
            return objectMapper.writeValueAsString(summary);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "摘要序列化失败");
        }
    }
```

> 注:`ValidationRunEntity` 的 `setStatus/setFinishedAt/setSummary` setter 需存在(M2-1 实体为可写实体,Persistable<UUID> 模式;若无 setter 则补——Explore 核实实体有 status/finishedAt/summary 字段但未确认 setter。若 setter 缺失,在实体补标准 setter,不破坏双构造函数模式)。`ValidationIssueEntity` 同理(`setCode/setSeverity/...` 应已存在,若缺补齐)。

- [ ] **Step 5: 编译 + 现有测试不回归**

```bash
cd services/studio-api && ./mvnw -q -DskipTests=false test -Dtest=ValidationApiIntegrationTest,SnapshotSerializerTest
```
期望:编译通过;ValidationApiIntegrationTest 现有用例**会失败**(startValidation 现在返回终态而非 RUNNING——`startValidationFreezesSnapshotAndCreatesRunningRun` 断言 status=RUNNING 将不再成立)。这是预期:Task 11 更新该测试以适配终态语义。本任务先确保**编译通过 + SnapshotSerializerTest 绿**;ValidationApiIntegrationTest 的更新留 Task 11。

```bash
cd services/studio-api && ./mvnw -q test -Dtest=SnapshotSerializerTest
```
期望:绿(序列化不受影响)。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationController.java
git commit -m "feat(studio-api): ValidationService 终态推进(同步调 worker + TX2 回写 PASSED/BLOCKED/FAILED)"
```

---

## Task 11: 校验闭环集成测试更新 + compose 构建验证

**Files:**
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java`

**Interfaces:**
- Consumes:`MapWorkerClient`(Task 9)、`ManifestService`(Task 8)、`PointCloudManifest` 契约(`getBoundingBox()` 返回 `List<Double>`)、`MapWorkerResponse`(Task 9 record)、`UpdateAssetManifestRequest`(`manifestUri` 字段)、`PATCH /api/v1/gateway/assets/{assetId}/manifest`(SYSTEM_WORKER 角色,见 `AssetController.java:51`)、`GET /api/v1/map-sessions/{sessionId}`(返回 `MapSession`,含 `pointCloudAssetId`,见 `SessionController.java:62`)。
- Produces:覆盖 PASSED/BLOCKED/FAILED 三终态的集成测试,替代 M2-1 仅断言 RUNNING 的骨架测试。

**说明:** Task 10 后 `ValidationController.startValidation` 改为 TX1(冻结+RUNNING)→ `runToCompletion`(调 worker + TX2 写终态)两步编排,**返回的是终态 run**而非 RUNNING。因此 M2-1 留下的断言 `status="RUNNING"` 的用例必须更新。

为避免集成测试依赖真实 MinIO(map-worker 在本片也无真实输入),`MapWorkerClient` 与 `ManifestService` 用 `@MockBean` 替换。但 `buildWorkerRequest` 要求 `asset.getManifestUri() != null`(否则 `finalizeAsFailed`),故测试必须在 fixture 资产上 PATCH 一个 manifestUri(SYSTEM_WORKER token),再由被 mock 的 `ManifestService.readManifest` 返回带 `boundingBox` 的 manifest。

- [ ] **Step 1: 改测试类头——加 `@MockBean` + `@BeforeEach` 默认桩**

替换 import 与类字段,加入 `MapWorkerClient`、`ManifestService` 的 `@MockBean`,以及一个 `@BeforeEach` 配置默认(绿)桩:

```java
package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ValidationModule 端到端集成测试(M2-2)。
 *
 * <p>覆盖校验闭环三终态:PASSED(worker 返回空 issues)/ BLOCKED(BLOCKING issue)/
 * FAILED(worker 调用抛异常)。MapWorkerClient 与 ManifestService 以 @MockBean 替换,
 * 避免依赖真实 map-worker 容器与 MinIO;fixture 资产经 PATCH 写入 manifestUri,
 * 使 buildWorkerRequest 能走到被 mock 的 ManifestService。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ValidationApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RevisionSnapshotRepository snapshotRepository;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 默认(绿)桩:manifest 带合法 bbox;worker 返回空 issues → 终态 PASSED。 */
    @BeforeEach
    void stubDefaults() {
        lenient().when(manifestService.readManifest(any()))
                .thenReturn(fixtureManifest());
        lenient().when(mapWorkerClient.validate(any()))
                .thenReturn(new MapWorkerResponse(List.of(),
                        new MapWorkerResponse.Summary(0, 0, Map.of())));
    }

    private PointCloudManifest fixtureManifest() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(-1.0, -1.0, -1.0, 1.0, 1.0, 1.0));
        return m;
    }

    /**
     * fixture 资产默认无 manifestUri(SessionFixtures 只登记资产)。
     * buildWorkerRequest 要求 manifestUri 非空,故取会话 assetId 后用 SYSTEM_WORKER
     * token PATCH 一个 manifestUri(真实读取已被 mock 的 ManifestService 接管)。
     */
    private void prepareManifestUri(String sessionId, String editorToken) throws Exception {
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText();
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://manifest/fixture.json\"}"))
                .andExpect(status().isOk());
    }
```

> 注:`PointCloudManifest` 是 openapi 生成的 POJO(有 `setBoundingBox(List<Double>)` setter,见契约 `studio-api.yaml:753` `boundingBox: number[]`)。若生成器实际产出 `List<BigDecimal>`,把 `List.of(-1.0,...)` 改为 `List.of(BigDecimal.valueOf(-1.0),...)`——以编译为准。`MapWorkerResponse` / `MapWorkerResponse.Summary` 为 Task 9 定义的 record(见计划 DTO 节)。

- [ ] **Step 2: 更新现有 4 个断言 RUNNING 的用例为终态**

把 `startValidationFreezesSnapshotAndCreatesRunningRun` 改名并改断言为 PASSED(默认桩返回空 issues):

```java
    @Test
    void startValidationFreezesSnapshotAndReachesPassedTerminalState() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        long snapshotCountBefore = snapshotRepository.count();

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.ruleSetVersion").value("2026.1"))
                .andExpect(jsonPath("$.snapshotHash").isNotEmpty())
                .andExpect(jsonPath("$.finishedAt").exists())
                .andReturn().getResponse().getContentAsString();

        JsonNode run = objectMapper.readTree(body);
        assertThat(snapshotRepository.count()).isEqualTo(snapshotCountBefore + 1L);
        assertThat(run.get("snapshotHash").asText()).hasSize(64);
    }
```

`identicalDraftContentProducesIdenticalSnapshotHash` 不变(快照哈希与终态无关,默认桩下两次都 PASSED,哈希一致)。它内部走 `startValidationAndReadHash`,该 helper 现需先 `prepareManifestUri`(见 Step 5),断言不改。

`getValidationRunReturnsPersistedRun`:把 `$.status` 期望由 `RUNNING` 改为 `PASSED`(默认桩):

```java
                .andExpect(jsonPath("$.status").value("PASSED"));
```

`listIssuesReturnsEmptyListForFreshRun`:默认桩返回空 issues,终态 PASSED,issues 列表仍为空——断言不变(`$.length()` 为 0)。

> `unknownValidationRunReturns404WithValidationRunNotFound`、`reviewerCanReadButCannotStartValidation`、`noTokenIsRejected` 三个权限/404 用例与终态无关,断言不变。但 `reviewerCanReadButCannotStartValidation` 内部用 `startValidationAndReadId`(以 editor 身份触发校验),该 helper 已在 Step 5 内置 `prepareManifestUri`,无需改动。

- [ ] **Step 3: 新增 BLOCKED 用例——worker 返回 BLOCKING issue**

```java
    @Test
    void validationBlocksWhenWorkerReturnsBlockingIssue() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // 覆盖默认桩:worker 返回 1 个 BLOCKING issue(几何自交,锚点在 bbox 内)
        var blocking = new MapWorkerResponse.Issue(
                "GEO-101", "BLOCKING", "线段自交", null,
                new MapWorkerResponse.Anchor(0.0, 0.0, 0.0));
        when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
                List.of(blocking),
                new MapWorkerResponse.Summary(1, 0, Map.of("WAYPOINT", 1))));

        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.summary.blockingCount").value(1));

        // 阻塞性结论落库且可查(不变量:阻塞项门禁 + 问题定位)
        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("GEO-101"))
                .andExpect(jsonPath("$[0].severity").value("BLOCKING"));
    }
```

- [ ] **Step 4: 新增 FAILED 用例——worker 调用抛异常**

```java
    @Test
    void validationFailsWhenWorkerCallThrows() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // 覆盖默认桩:worker 超时/5xx → MapWorkerCallException → FAILED(约束 6:系统故障)
        when(mapWorkerClient.validate(any()))
                .thenThrow(new MapWorkerCallException("map-worker 超时", new RuntimeException()));

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // 约束 6:FAILED = 系统故障,用户重试;HTTP 200(端点成功执行,终态是 FAILED)
        assertThat(objectMapper.readTree(body).get("status").asText()).isEqualTo("FAILED");
    }
```

> `MapWorkerCallException` 构造签名见 Task 9(计划 DTO/异常节);若其为 `(String message, Throwable cause)`,上面写法成立;若仅 `(String message)`,去掉第二参数。以 Task 9 实际定义为准。

- [ ] **Step 5: 更新 helper `startValidationRaw`——校验前先 prepareManifestUri**

三个 helper(`startValidationRaw`/`startValidationAndReadId`/`startValidationAndReadHash`)都走 `startValidationRaw`,只需改它:在取锁**之前**调用 `prepareManifestUri(sessionId, token)`。

```java
    private String startValidationRaw(String sessionId, String token) throws Exception {
        // 前置条件 1:资产需有 manifestUri(buildWorkerRequest 要求非空)。
        prepareManifestUri(sessionId, token);
        // 前置条件 2:会话必须已存在草稿(revision),取锁创建 version=0 草稿;同 editor 续期无副作用。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        return mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
```

> `startValidationFreezesSnapshotAndReachesPassedTerminalState`(Step 2)与 BLOCKED/FAILED 两个新用例各自内联取锁+校验、不经过 helper,故它们各自显式调用 `prepareManifestUri`(已在各用例步骤中)。**自检**:每个走校验的用例在校验前都调用了 `prepareManifestUri`,否则 `buildWorkerRequest` 命中 `manifestUri == null` → FAILED,污染断言。

- [ ] **Step 6: 运行集成测试,确认通过**

```bash
cd services/studio-api && ./mvnw -q test -Dtest=ValidationApiIntegrationTest
```

期望:全部用例绿(PASSED/BLOCKED/FAILED 三终态 + 权限/404 + 哈希一致性)。若出现 `UnnecessaryStubbingException`,Step 1 默认桩已用 `lenient()`,不会因权限/404 用例不触发 worker 而报错。

- [ ] **Step 7: 跑全量 studio-api 测试,确认无回归**

```bash
cd services/studio-api && ./mvnw -q test
```

期望:全绿。`ManifestServiceTest`(Task 8)、`MapWorkerClientTest`(Task 9)不受本任务影响。

- [ ] **Step 8: compose 构建验证(map-worker 镜像可构建)**

```bash
docker compose -f infra/compose/compose.yaml build map-worker
```

期望:多阶段构建成功(Task 1 的 Dockerfile + Task 2-7 的 Python 源码)。

冒烟:启动 map-worker 并打空体 `/internal/validate`,确认返回 4xx(Task 7 的错误处理器生效):

```bash
docker compose -f infra/compose/compose.yaml up -d map-worker
# 等待健康检查通过后:
curl -s -o /dev/null -w "%{http_code}" -X POST http://localhost:8081/internal/validate \
  -H "Content-Type: application/json" -d '{}'
docker compose -f infra/compose/compose.yaml down
```

期望:HTTP 4xx(空体校验失败,Task 7 的 pydantic 校验或异常处理器;具体码以 Task 7 实现为准,4xx 即可)。

> 若本环境无 Docker,标记本步为"手动验证待执行",不阻塞计划完成——但**不得跳过记录**。在 PR 描述里附上构建日志或截图。

- [ ] **Step 9: Commit**

```bash
git add services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java
git commit -m "test(studio-api): 校验闭环三终态集成测试(PASSED/BLOCKED/FAILED)+ MapWorkerClient/ManifestService mock"
```

---
