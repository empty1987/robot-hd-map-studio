# M2-5 设计规格:Lanelet2 拓扑缝合 + .osm 生成 + 回读验证

> 上游权威规格:`docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md`(下称"上游规格")。
> 事实基础:`docs/adr/0001-lanelet2-mapping-vertical-slice.md`(下称"ADR-0001")。
> 本规格只覆盖 M2-5(map-worker 侧 building/ 子系统 + /internal/build 端点),不覆盖 M2-6(studio-api PackageModule)。

## 1. 范围与退出门槛

**M2-5 范围(上游规格第 359 行)**:拓扑缝合 + `.osm` 生成 + lanelet2 回读验证。

**退出门槛**:ADR-0001 点名的缝合测试全部通过(含反证)。即:
- 两条端点坐标一致但不同 operationId 的通道 → 缝合后共享同一 node id。
- 端点距离刚好超过容差 → 两个不同 node id。
- 三条通道端点汇聚一点 → 一个 node。
- 缝合后坐标取簇内均值。
- **反证**:关掉缝合,LL2-402 路由图连通性断言必须失败。

**M2-5 不做**:不改 studio-api;不建 `map_package` 表;不组装完整 MapPackageManifest(那是 M2-6);不做 Autoware 实际加载(那是 M3)。

## 2. 现状基线(探查结论)

### 2.1 map-worker 已有(可复用)

| 文件 | 现状 | M2-5 复用点 |
|---|---|---|
| `app/coordinates.py` | `reverse_project(origin_lat, origin_lon, x, y) -> (lat, lon)`,常量 `METERS_PER_DEGREE_LAT=111320.0`(来自 config.py)。**无调用方,M2-5 首次接线** | osm_writer 写 node lat/lon 时唯一调用入口(全局约束 1) |
| `app/geometry.py` | `channel_endpoints(feature)->((x,y,z),(x,y,z))`、`endpoint_distance(a,b)->float`(Z 不参与)、`segment_midpoint(a,b)`、`points_of(feature)`、`feature_centroid(feature)` | stitching.py 复用 `channel_endpoints`+`endpoint_distance`+`ENDPOINT_TOLERANCE_M`,与 TOPO-201 同构 |
| `app/config.py` | `ENDPOINT_TOLERANCE_M = float(env "MAP_WORKER_ENDPOINT_TOLERANCE_M", "0.5")` | stitching 与 TOPO-201 共用同一判据(全局约束 2) |
| `app/features.py` | `parse_features(snapshot_content)->list[ParsedFeature]`、`parse_source(snapshot_content)->dict`。`ParsedFeature(id, feature_type, geometry_type, coordinates, properties)` frozen dataclass。CHANNEL 是 LineString,`coordinates=[[x,y,z],...]` | stitching 输入 parse_features 结果 |
| `app/models.py` | `CamelModel` 基类(alias_generator=to_camel, populate_by_name=True);`ValidateRequest/ValidateResponse/PointCloudMeta/Origin/BoundingBox`;全局 `ValueError→400 BAD_SNAPSHOT` handler | BuildRequest/BuildResponse 照此范式 |
| `app/main.py` | `/health`、`/internal/validate`(trace_id 透传) | /internal/build 照此范式 |
| `app/validation/result.py` | `Issue`/`Severity`/`ValidationSummary` | LL2-4xx 复用 Issue 结构 |
| `app/validation/rules_topology.py` | `_topo_201_endpoint_connectivity` 端点配对逻辑,与缝合高度同构 | 参考实现,不直接复用(校验是读,缝合是写) |

### 2.2 map-worker 缺(M2-5 新建)

- `app/building/__init__.py`
- `app/building/stitching.py` — 拓扑缝合
- `app/building/osm_writer.py` — 手写 .osm XML
- `app/building/verifier.py` — 官方 lanelet2 库回读验证(LL2-4xx)
- `app/building/packaging.py` — sha256 + MinIO 上传
- `app/models.py` 追加 `BuildRequest/BuildResponse`
- `app/main.py` 追加 `/internal/build` 端点
- `app/building/runner.py` — 构建编排(缝合→生成→回读→上传→响应)

### 2.3 studio-api 现状(M2-5 不动,仅记录边界)

- `map_package` 表未建(V4 只建 revision_snapshot/validation_run/validation_issue)。M2-6 建。
- `MapWorkerClient` 只有 `validate(...)` 方法,无 `build(...)`。M2-6 加。
- 错误码 `BUILD_FAILED`/`VALIDATION_NOT_PASSED` 已在 openapi 定义,M2-6 直接用。
- `SnapshotSerializer` 已完整(source 段含 assetId/srid/origin{x,y,z}/sha256)。build 请求复用同一 snapshot_id(全局约束 3)。
- MinIO:studio-api 只有读(getObject,`ManifestService`),无写封装。规格数据流(130-138)写明 **map-worker 负责上传 .osm + 算 sha256**,studio-api 只持久化。M2-5 在 map-worker 加 MinIO 写能力。
- `MapPackageManifest` schema 未在 contracts 定义。M2-6 建。
- 哈希链前 3 环已落地(pointCloudSha256→snapshotHash→validationRunId),第 4 环 lanelet2Sha256 由 M2-5 计算、M2-6 组装进 manifest。

## 3. 核心设计裁决

### 裁决 R1:lat/lon 反算用固定占位基准

**问题**:`reverse_project(origin_lat, origin_lon, x, y)` 形参是经纬度基准,但 `PointCloudMeta.origin = {x,y,z}` 是 metric 局部原点,**无 lat/lon**。园区 LIO-SAM 产局部坐标,不一定有全球经纬度。

**依据**:
- ADR-0001 第 82 行:lat/lon 属性必须存在(否则解析器崩)且同份地图内部自洽;`local_x/local_y/ele` 才是 Autoware map_loader 真正用的。
- ADR-0001 第 67-69 行踩坑:占位 lat/lon 全填相同值 → LocalCartesianProjector 投影到同一点 → 假阳性连通。修正:lat/lon 必须按局部 x/y 反算后彼此可区分。

**裁决**:`coordinates.py` 导出常量 `PLACEHOLDER_ORIGIN_LAT = 0.0`、`PLACEHOLDER_ORIGIN_LON = 0.0`。osm_writer 调 `reverse_project(0.0, 0.0, x, y)` 反算每个 node 的 lat/lon。因 cos(0)=1,`lat = y/111320`、`lon = x/111320`,不同 (x,y) → 不同 (lat,lon),满足"自洽可区分"。同时每个 node 写 `local_x`/`local_y`/`ele` 标签(Autoware 用)。**不改 PointCloudMeta 数据模型**。

`reverse_project` 形参保留 origin_lat/origin_lon(向后兼容签名),但 M2-5 调用方固定传 (0.0, 0.0)。

**代价若错**:LocalCartesianProjector 在赤道(origin=0,0)附近数值最稳定(无奇异),不会错。风险极低。

### 裁决 R2:lanelet2 用 PyPI 预编译 wheel,生成不用库

**问题**:map-worker `python:3.11-slim` 无编译链。lanelet2 源码编译需 cmake/boost/eigen,镜像数 GB。

**依据**:
- 上游规格第 72 行:生成不用 lanelet2 库,回读才用。base 库 Python 绑定只认 lat/lon,local_x/local_y 被忽略(那是 Autoware 后处理)。
- PyPI lanelet2 v1.2.3 有 cp311 manylinux_2_27/2_31_x86_64 预编译 wheel。manylinux wheel 按定义 bundle 非 glibc 动态依赖。

**裁决**:
- `osm_writer.py` 用 stdlib `xml.etree.ElementTree` 手写 XML,**不依赖 lanelet2**。
- `verifier.py` 用 `pip install lanelet2==1.2.3` 预编译 wheel。Dockerfile **不加** build-essential/cmake/boost/eigen。
- pyproject.toml 追加 `lanelet2==1.2.3` 与 `minio>=7.2.0`(后者用于上传 .osm,见 R4)。

**风险与缓解**:预编译 wheel 可能有动态库依赖未 bundle。**计划 Task 1 最早在容器内验证 `python -c "import lanelet2"`**。若失败,退回方案 B:Dockerfile builder 加 `apt-get install -y libboost-all-dev libeigen3-dev`(只装运行时库,不源码编译 lanelet2 本身)。若仍失败,方案 C:verifier 用独立 lanelet2 C++ 二进制 sidecar(超出 MVP,记 TODO)。

### 裁决 R3:双向通道拆 lanelet(MVP 简化)

**问题**:CHANNEL direction FORWARD/REVERSE/BOTH 如何映射 lanelet2 lanelet。ADR-0001 第 74 行:双向"互为反向配对(adjacentLeft/adjacentRight)"未验证。CHANNEL properties 是否有 width 字段未确认。

**裁决(YAGNI)**:
- 每个 CHANNEL 生成一个 lanelet(单向)或两个 lanelet(BOTH)。
- `left_bound` 与 `right_bound` 均引用通道线本身的 node 序列(MVP **无宽度偏移**,left=right 同 node 序列)。后续可加 width 字段做偏移,但 M2-5 退出门槛不含此。
- direction 决定顶点序:
  - `FORWARD`:原始顶点序。
  - `REVERSE`:反转顶点序后生成 lanelet。
  - `BOTH`:生成两个反向 lanelet,互为 `adjacentLeft`/`adjacentRight` 关系(`relation` 标签 `adjacentLeft`/`adjacentRight` 互指对方 lanelet_id)。
- 缝合只缝端点:每个 lanelet 的首尾 node(=通道首尾点)参与端点聚类,中间顶点各自独立 node(不参与缝合)。见第 5 节。

**代价若错**:无宽度偏移 → lanelet 退化为线(left=right)。LL2-4xx 静态规则不强制宽度。M2-5 退出门槛是"缝合测试+回读连通",不含 Autoware 实际加载(M3)。可接受。若 CHANNEL.properties 含 width,计划实施时核实并升级(记为 spec 待核实项,不阻塞)。

### 裁决 R4:map-worker 负责上传 .osm + 算 sha256

**问题**:规格数据流(130-138)写明 map-worker 上传 .osm 到 MinIO + 算 sha256 + 回传 osm_object_key/lanelet2_sha256,studio-api 只持久化。但 map-worker 当前无 MinIO 写能力。

**裁决**:
- `packaging.py` 用 `minio` Python 客户端上传 .osm 到 bucket `lanelet2`(key 格式 `{validationRunId}/{snapshotId}.osm`),返回 `s3://lanelet2/{key}` 形式 osm_object_key。
- sha256 算法:`hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()`(64 位小写十六进制,与 studio-api `SnapshotSerializer.sha256` 同口径)。
- map-worker compose 追加环境变量:`MINIO_ENDPOINT`/`MINIO_ACCESS_KEY`/`MINIO_SECRET_KEY`/`MINIO_LANELET2_BUCKET`(默认 `lanelet2`)。
- **分层测试**:stitching/osm_writer/verifier 是纯函数,单测无需 MinIO。`/internal/build` 端点集成测试用 testcontainers-minio 或 docker compose MinIO。

## 4. 模块设计

### 4.1 building/stitching.py

```python
from dataclasses import dataclass

@dataclass(frozen=True)
class StitchedNode:
    """缝合后的一个 .osm node。端点簇合并为一个 node,坐标取簇内均值。"""
    node_id: int            # .osm node id(从 1 递增)
    lat: float              # reverse_project 反算(占位经纬度,自洽可区分)
    lon: float
    local_x: float          # 局部坐标(Autoware map_loader 用,标签)
    local_y: float
    ele: float              # 高程

@dataclass(frozen=True)
class StitchedLanelet:
    """缝合后的一条 lanelet。left/right bound 均引用 node 序列(MVP 无宽度,left=right)。"""
    lanelet_id: int         # .osm way/relation id(从 1001 递增,避开 node id 段)
    direction: str          # FORWARD / REVERSE
    left_node_ids: list[int]   # bound node id 序列(首尾为缝合端点,中间为独立 node)
    right_node_ids: list[int]  # MVP 中 == left_node_ids
    paired_lanelet_id: int | None  # BOTH 方向时指向反向配对 lanelet,否则 None

@dataclass(frozen=True)
class StitchResult:
    nodes: list[StitchedNode]
    lanelets: list[StitchedLanelet]

def stitch_channels(
    features: list[ParsedFeature],
    tolerance: float = ENDPOINT_TOLERANCE_M,
) -> StitchResult:
    """
    拓扑缝合:收集全部 CHANNEL 端点(首点+尾点) → 空间聚类(两端点距离 ≤ tolerance
    归为一簇) → 每簇分配一个 node id,坐标取簇内均值 → 中间顶点各自独立 node id
    (不参与缝合) → 生成 lanelet 时首尾引用簇的 node id。
    只缝端点,不缝中间交叉点(上游规格第 225-227 行)。
    """
```

**算法步骤**:
1. 遍历所有 `feature_type == "CHANNEL"` 的 ParsedFeature,用 `geometry.channel_endpoints` 取首尾端点(每通道 2 个,记为 head/tail,标记来自哪条通道哪端)。
2. 端点聚类:两两用 `geometry.endpoint_distance`(XY,Z 不参与)比较,距离 ≤ `tolerance` 归同一簇(单链聚类:任一与簇内已有成员 ≤ tolerance 即并入)。
3. 每簇分配一个 node_id(从 1 递增),坐标取簇内所有端点的 XY 均值 + Z 均值,经 `reverse_project(0.0, 0.0, x, y)` 反算 lat/lon。
4. 每条通道的中间顶点(非首尾)各自独立分配 node_id(从簇 node_id 之后继续递增),坐标取顶点本身,反算 lat/lon。
5. 生成 lanelet:按 direction 决定顶点序(FORWARD 原序/REVERSE 反转/BOTH 拆两个),`left_node_ids` = `right_node_ids` = [首端点簇 node_id, 中间独立 node_id..., 尾端点簇 node_id]。BOTH 时两个 lanelet 互指 `paired_lanelet_id`。

### 4.2 building/osm_writer.py

```python
import xml.etree.ElementTree as ET

def write_osm(result: StitchResult) -> str:
    """
    手写 .osm XML(不依赖 lanelet2 库)。
    - <osm> 根,version="0.6" generator="hd-map-studio-map-worker"
    - 每个 StitchedNode → <node id lat lon><tag k="local_x" v=.../><tag k="local_y" v=.../><tag k="ele" v=.../></node>
    - 每个 lanelet:left bound 与 right bound 各生成一条 <way>(MVP 中引用相同 node 序列),
      再生成一条 <relation type="lanelet"><member role="left" ref=left_way_id/><member role="right" ref=right_way_id/>...</relation>
    - BOTH 方向:relation 追加 <tag k="adjacentLeft"/"adjacentRight" v=paired_lanelet_id/> 互指
    返回 UTF-8 XML 字符串。
    """
```

**lanelet2 .osm 约定**:
- node id 必须为整数,从 1 递增。
- way id 从 1001 递增(避开 node id 段)。
- relation id 从 5001 递增。
- lanelet 的 left/right bound 是 `<way>`,通过 `<relation type="lanelet">` 的 `<member role="left"/"right">` 引用。
- lat/lon 属性必须存在(防解析器崩)。
- local_x/local_y/ele 作为 `<tag>` 写入 node(Autoware map_loader 后处理用)。

### 4.3 building/verifier.py

```python
import lanelet2  # PyPI 预编译 wheel

def verify_osm(result: StitchResult, osm_xml: str) -> list[Issue]:
    """
    官方 lanelet2 库回读验证 → LL2-4xx。
    失败返回非空 issues(调用方据此不产出文件,返回 issues 给 studio-api)。
    成功返回空列表。
    """
```

**LL2-4xx 规则(全 BLOCKING,仅构建阶段运行)**:

| 码 | 检查 | 实现 |
|---|---|---|
| LL2-401 | .osm 能被官方 lanelet2 库无警告加载 | `lanelet2.io.loadRobust` 或 `load` + projector(Origin(0,0));捕获异常→issue,检查 warnings |
| LL2-402 | 路由图连通性与缝合前拓扑预期一致 | `lanelet2.routing.RoutingGraph(map, traffic_rules)`;对每对缝合后应连通的 lanelet(共享端点簇 node 的)断言 `following`/`shortestPath` 非空 |
| LL2-403 | Autoware 强制元素(regulatory_element 存在等) | 静态检查 .osm 是否含 `<relation type="regulatory_element">`(MVP 占位,见下) |
| LL2-404 | turn_direction 强制 | 静态检查 lanelet relation 是否含 `<tag k="turn_direction">`(MVP 占位,见下) |

**LL2-403/404 边界(静态检查,不引入 autoware_lanelet2_extension)**:MVP 阶段 map-worker 不依赖 Autoware 扩展库。LL2-403/404 用 XML 静态检查(`<tag>` 存在性)。M2-5 夹具若不含 regulatory_element/turn_direction,则 LL2-403/404 在 M2-5 **降级为不阻断**(记 TODO),或夹具补最小合规标签。计划阶段决策:夹具补标签,使 LL2-403/404 可静态校验。

### 4.4 building/packaging.py

```python
import hashlib
from minio import Minio

def compute_sha256(osm_xml: str) -> str:
    """sha256(UTF-8 字节) → 64 位小写十六进制。与 studio-api SnapshotSerializer.sha256 同口径。"""
    return hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()

def upload_osm(osm_xml: str, snapshot_id: str, validation_run_id: str, minio_client: Minio, bucket: str) -> str:
    """上传 .osm 到 MinIO,返回 s3://{bucket}/{validationRunId}/{snapshotId}.osm。"""
    object_key = f"{validation_run_id}/{snapshot_id}.osm"
    minio_client.put_object(bucket, object_key, io.BytesIO(osm_xml.encode("utf-8")), length=len(osm_xml.encode("utf-8")), content_type="application/xml")
    return f"s3://{bucket}/{object_key}"
```

### 4.5 building/runner.py(构建编排)

```python
def run_build(snapshot_content: dict, point_cloud_meta: PointCloudMeta, validation_run_id: UUID) -> BuildResult:
    """
    构建编排:解析 → 缝合 → 生成 .osm → 回读验证 → (失败返回 issues 不产出) → 上传 + sha256 → 组装响应。
    失败(issues 非空)时不上传、不返回 osm_object_key/sha256,只返回 issues。
    """
    features = parse_features(snapshot_content)
    stitch_result = stitch_channels(features)
    osm_xml = write_osm(stitch_result)
    issues = verify_osm(stitch_result, osm_xml)
    if issues:
        return BuildResult(osm_object_key=None, lanelet2_sha256=None, issues=issues)
    sha256 = compute_sha256(osm_xml)
    osm_object_key = upload_osm(osm_xml, snapshot_id, validation_run_id, minio_client, bucket)
    return BuildResult(osm_object_key=osm_object_key, lanelet2_sha256=sha256, issues=[])
```

### 4.6 models.py 追加

```python
class BuildRequest(CamelModel):
    snapshot_id: UUID
    snapshot_content: dict
    point_cloud_meta: PointCloudMeta
    validation_run_id: UUID

class BuildResponse(CamelModel):
    osm_object_key: str | None    # 失败时 None
    lanelet2_sha256: str | None   # 失败时 None
    issues: list[Issue]            # 非空表示 LL2-4xx 失败
```

### 4.7 main.py 追加端点

```python
@app.post("/internal/build", response_model=BuildResponse)
async def build(request: Request, req: BuildRequest) -> BuildResponse:
    trace_id = request.headers.get("x-trace-id", "unknown")
    return run_build(req.snapshot_content, req.point_cloud_meta, req.validation_run_id)
```

## 5. 数据流

```
studio-api(M2-6) ─POST /internal/build─▶ map-worker
   请求:{ snapshotId, snapshotContent, pointCloudMeta, validationRunId }

map-worker /internal/build:
  1. parse_features(snapshotContent) → list[ParsedFeature]
  2. stitch_channels(features) → StitchResult      [缝合:端点聚类]
  3. write_osm(StitchResult) → osm_xml              [手写 XML]
  4. verify_osm(StitchResult, osm_xml) → issues     [lanelet2 库回读 → LL2-4xx]
  5. if issues: 返回 { osmObjectKey:null, lanelet2Sha256:null, issues }   [不产出]
  6. compute_sha256(osm_xml) → lanelet2Sha256
  7. upload_osm(...) → osmObjectKey (s3://lanelet2/{runId}/{snapId}.osm)
  8. 返回 { osmObjectKey, lanelet2Sha256, issues:[] }

studio-api(M2-6) 据响应写 MapPackage(READY/FAILED)+ 组装 manifest
```

**哈希链(全局约束 7)**:PointCloudAsset.sha256 → revisionSnapshotHash → validationRunId → **lanelet2Sha256(M2-5 算)** → 包清单(M2-6 组装)。M2-5 产出 lanelet2Sha256,回传给 studio-api。

## 6. 测试矩阵

### 6.1 stitching.py 单测(ADR 点名 5 测试)

| # | 场景 | 断言 |
|---|---|---|
| T1 | 两条 CHANNEL,端点坐标完全一致(不同 operationId) | 两通道首尾共享同一簇 node_id(端点 → 同 node) |
| T2 | 两条 CHANNEL,端点距离 = tolerance + ε(刚好超过) | 两端点 → 两个不同 node_id |
| T3 | 三条 CHANNEL,端点汇聚同一点 | 三个端点 → 一个 node |
| T4 | 一条 CHANNEL 端点 + 另一通道端点距离 ≤ tolerance | 缝合后 node 坐标 = 簇内端点 XY/Z 均值 |
| T5(反证) | 同 T1 数据,但 `stitch_channels(..., tolerance=0.0)` 关缝合 | 首尾 node 各自独立(不共享),回读时 LL2-402 连通性断言失败 |

### 6.2 osm_writer.py 单测

- 生成的 XML 能被 `xml.etree.ElementTree.fromstring` 解析(无 XML 语法错误)。
- 每个 node 含 lat/lon/local_x/local_y/ele 标签。
- lanelet relation 含 left/right member。
- BOTH 方向生成两个 relation,互指 adjacentLeft/adjacentRight。

### 6.3 verifier.py 单测(LL2-4xx)

- LL2-401:合法 .osm → 无 issue;故意损坏 XML → issue。
- LL2-402:T1 缝合数据 → 回读路由图连通断言通过(无 issue);T5 反证(关缝合)→ 连通断言失败(有 issue)。
- LL2-403/404:夹具补最小合规标签后静态检查通过。

### 6.4 /internal/build 端点集成测试

- 固定夹具(去标识化小型点云 + 通道草稿)直接调端点,断言响应含 osmObjectKey + lanelet2Sha256 + issues 空。
- 注入断连通道夹具(TOPO-201 触发数据)→ 构建时 LL2-402 失败 → issues 非空 → 不产出文件(osmObjectKey/sha256 为 null)。
- MinIO 用 testcontainers-minio 或 docker compose MinIO。

## 7. 依赖与容器变更

### 7.1 pyproject.toml 追加

```toml
dependencies = [
  "fastapi>=0.115.0",
  "uvicorn[standard]>=0.30.0",
  "pydantic>=2.9.0",
  "shapely>=2.0.0",
  "lanelet2==1.2.3",       # 新增:回读验证(预编译 wheel)
  "minio>=7.2.0",          # 新增:上传 .osm
]
```

### 7.2 Dockerfile

- builder 阶段 `pip install .` 会拉 lanelet2 cp311 manylinux wheel + minio。
- **Task 1 最早验证**:`python -c "import lanelet2; print(lanelet2.__version__)"` 在容器内通过。
- 若失败:builder 加 `apt-get install -y libboost-all-dev libeigen3-dev`(运行时库,不源码编译 lanelet2)。

### 7.3 docker compose

map-worker service 追加环境变量:
```yaml
MINIO_ENDPOINT: http://minio:9000
MINIO_ACCESS_KEY: ${MINIO_ROOT_USER:-minioadmin}
MINIO_SECRET_KEY: ${MINIO_ROOT_PASSWORD:-minioadmin}
MINIO_LANELET2_BUCKET: lanelet2
```
并确保 `lanelet2` bucket 在 MinIO 初始化时创建(infra/compose MinIO init 或 asset-worker 既有 bucket 创建逻辑复用)。

## 8. 全局约束对齐

| 约束 | 落实 |
|---|---|
| 1. coordinates.py 是 lat/lon 反算唯一实现 | osm_writer 调 `reverse_project`,不另实现。校验在局部坐标做不需 lat/lon |
| 2. ENDPOINT_TOLERANCE_M 单一常量 | stitching 与 TOPO-201 共 import `config.ENDPOINT_TOLERANCE_M` |
| 3. 构建复用校验同一 snapshot_id | BuildRequest 含 snapshotId/snapshotContent,M2-6 studio-api 复用 buildWorkerRequest 组装同一快照 |
| 4. 发布包绑定唯一 MapPackage + 回滚源 | M2-6 落地,M2-5 仅产出 lanelet2Sha256/osmObjectKey |
| 5. 软删除 | CHANNEL 不涉及删除(快照已冻结只读) |
| 6. 贴地编辑 | CHANNEL 坐标来自冻结快照,不在 M2-5 范围 |
| 7. 哈希链 | M2-5 产出 lanelet2Sha256(第 4 环),回传 studio-api,M2-6 组装进 manifest |

## 9. 待核实项(不阻塞,计划阶段核实)

1. CHANNEL.properties 是否含 width 字段 → 若有,裁决 R3 可升级为按 width 偏移 left/right bound。MVP 无 width 时不阻塞退出门槛。
2. lanelet2 预编译 wheel 在 python:3.11-slim 是否需额外 apt 库 → Task 1 验证。
3. LL2-403/404 夹具最小合规标签(regulatory_element/turn_direction)的具体形式 → 计划阶段定夹具。
4. ADR-0001 第 74 行:双向 lanelet adjacentLeft/adjacentRight 互指是否被 base 库路由图正确识别 → T1/T5 反证测试间接验证(BOTH 方向路由连通)。

## 10. M2-5/M2-6 边界与退出门槛

| 项 | M2-5(map-worker) | M2-6(studio-api) |
|---|---|---|
| building/ 包 | 全建 | 不动 |
| /internal/build 端点 | 建 | 不动 |
| MapWorkerClient.build() | 不动 | 加 |
| map_package 表/Entity | 不建 | V5 迁移建 |
| PackageService/Controller | 不建 | 建 |
| MapPackageManifest schema | 不建 | contracts 建 |
| 哈希链 manifest 组装 | 算 lanelet2Sha256 | 组装完整 manifest |
| MinIO 上传 .osm | map-worker 做 | 不做 |
| Worker 合约测试 | 固定夹具直接调端点 | 构建端到端 e2e |

**M2-5 退出门槛**:第 6 节测试矩阵全过(含 T5 反证),lanelet2 回读验证在容器内可运行。
