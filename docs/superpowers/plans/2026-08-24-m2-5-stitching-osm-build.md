# M2-5 拓扑缝合 + .osm 生成 + lanelet2 回读验证 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 map-worker 实现 Lanelet2 拓扑缝合算法、手写 .osm 生成、官方 lanelet2 库回读验证(LL2-4xx)与 /internal/build 端点,使 ADR-0001 点名的缝合测试(含反证)全部通过。

**Architecture:** map-worker 新增 `app/building/` 包(stitching/osm_writer/verifier/packaging/runner)+ `/internal/build` 端点。缝合复用既有 geometry 工具与 ENDPOINT_TOLERANCE_M(与 TOPO-201 同构)。生成手写 XML(不依赖 lanelet2 库),回读验证用 PyPI 预编译 lanelet2 wheel。map-worker 负责上传 .osm 到 MinIO + 算 sha256,失败(issues 非空)不产出文件。不改 studio-api(M2-6 边界)。

**Tech Stack:** Python 3.11、FastAPI、shapely、lanelet2==1.2.3(PyPI wheel)、minio、stdlib xml.etree.ElementTree、pytest。

**Spec:** `docs/superpowers/specs/2026-08-24-m2-5-stitching-osm-build-design.md`(本计划从该 spec 论证而来,executor 须同时读两者)

## Global Constraints

(逐条摘自 spec,executor 每个任务隐式遵守)

1. `coordinates.py` 的 `reverse_project` 是 lat/lon 反算唯一实现,osm_writer 调用它,不另实现;校验在局部坐标做不需 lat/lon。
2. `ENDPOINT_TOLERANCE_M` 单一常量(定义 `app/config.py`,默认 0.5,可经 `MAP_WORKER_ENDPOINT_TOLERANCE_M` 覆盖);stitching 与 TOPO-201 共 import 同一判据。
3. 构建复用校验同一 snapshot_id;BuildRequest 含 snapshotId/snapshotContent/pointCloudMeta/validationRunId。
4. lanelet2 库**只在 verifier 回读验证时用**;osm_writer 手写 XML,不依赖 lanelet2 库。
5. 占位 lat/lon 用固定基准 `PLACEHOLDER_ORIGIN_LAT=0.0`/`PLACEHOLDER_ORIGIN_LON=0.0`(定义 `app/coordinates.py`);每个 node 同时写 lat/lon 属性(防解析器崩)与 local_x/local_y/ele 标签(Autoware 用)。
6. sha256 算法 `hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()`(64 位小写十六进制,与 studio-api SnapshotSerializer.sha256 同口径)。
7. 缝合只缝端点(首尾),中间顶点各自独立 node,不参与缝合。
8. CHANNEL direction:FORWARD 原顶点序、REVERSE 反转、BOTH 拆两个反向 lanelet 互指 adjacentLeft/adjacentRight;left_bound 与 right_bound MVP 中引用同一 node 序列(无宽度偏移)。
9. 哈希链第 4 环 lanelet2Sha256 由 M2-5 计算,回传 studio-api(M2-6 组装 manifest)。
10. CamelModel 基类:JSON 键 camelCase、Python 字段 snake_case;`ValueError→400 BAD_SNAPSHOT` 全局 handler 已存在。

---

## File Structure

| 文件 | 职责 | 任务 |
|---|---|---|
| `services/map-worker/pyproject.toml`(改) | 加 lanelet2/minio 依赖 | T1 |
| `services/map-worker/Dockerfile`(改) | 验证 lanelet2 wheel 导入;失败加 apt 库 | T1 |
| `services/map-worker/app/config.py`(改) | 加 MinIO 配置常量 + lanelet2 bucket | T1 |
| `services/map-worker/app/coordinates.py`(改) | 加 PLACEHOLDER_ORIGIN_LAT/LON 常量 | T2 |
| `services/map-worker/app/building/__init__.py`(新) | 包标记 | T2 |
| `services/map-worker/app/building/stitching.py`(新) | 拓扑缝合:端点聚类→node 分配→lanelet 生成 | T2 |
| `services/map-worker/app/building/stitching_test.py`(新) | ADR 5 测试(T1-T4 + 反证数据)| T2 |
| `services/map-worker/app/building/osm_writer.py`(新) | 手写 .osm XML | T3 |
| `services/map-worker/app/building/osm_writer_test.py`(新) | XML 结构断言 | T3 |
| `services/map-worker/app/building/verifier.py`(新) | lanelet2 库回读 → LL2-4xx | T4 |
| `services/map-worker/app/building/verifier_test.py`(新) | LL2-401/402/403/404 + 反证(T5)| T4 |
| `services/map-worker/app/building/packaging.py`(新) | sha256 + MinIO 上传 | T5 |
| `services/map-worker/app/building/packaging_test.py`(新) | sha256 单测 + MinIO 集成 | T5 |
| `services/map-worker/app/building/runner.py`(新) | 构建编排 | T6 |
| `services/map-worker/app/models.py`(改) | BuildRequest/BuildResponse | T6 |
| `services/map-worker/app/main.py`(改) | /internal/build 端点 | T6 |
| `services/map-worker/app/building/runner_test.py`(新) | 端点集成测试 | T6 |
| `infra/compose/*.yml`(改) | map-worker MinIO 环境变量 + lanelet2 bucket | T7 |
| `docs/fixtures/`(改/新) | 构建夹具(小型通道草稿)| T7 |

---

### Task 1: 依赖与容器基建(lanelet2 wheel 导入验证 + MinIO 配置)

**Files:**
- Modify: `services/map-worker/pyproject.toml`
- Modify: `services/map-worker/Dockerfile`
- Modify: `services/map-worker/app/config.py`
- Test: 容器内 `python -c "import lanelet2"` + `python -c "from minio import Minio"`

**Interfaces:**
- Produces: `config.py` 导出 `MINIO_ENDPOINT`/`MINIO_ACCESS_KEY`/`MINIO_SECRET_KEY`/`MINIO_LANELET2_BUCKET` 常量;pyproject 含 `lanelet2==1.2.3`/`minio>=7.2.0`。后续 task 复用。

**背景:** spec 裁决 R2 的最早风险验证点。`python:3.11-slim` 无编译链,但 lanelet2 有 cp311 manylinux 预编译 wheel,理论上直接装。若 wheel 有未 bundle 的动态库依赖,本任务最早暴露。

- [ ] **Step 1: pyproject.toml 加依赖**

Modify `services/map-worker/pyproject.toml` 的 `[project].dependencies`,在 `shapely>=2.0.0` 后追加:

```toml
    "lanelet2==1.2.3",
    "minio>=7.2.0",
```

dev 依赖追加(集成测试用 testcontainers 或直接用 compose MinIO;若团队偏好 testcontainers 则加,否则用既有 compose):
```toml
    # 仅当选用 testcontainers 时追加:
    "testcontainers[minio]>=4.7.0",
```

> **裁决:** M2-5 优先用 docker compose 已有的 MinIO 服务做集成测试(避免引入 testcontainers 新依赖,符合 YAGNI)。故 dev 依赖**不加** testcontainers,集成测试用 compose MinIO。若实施时发现 compose MinIO 难以在 pytest 中拉起,再退回 testcontainers。

- [ ] **Step 2: config.py 加 MinIO 配置**

Modify `services/map-worker/app/config.py`,在文件末尾追加(沿用既有 `os.environ.get` 范式):

```python
# MinIO 配置(map-worker 上传 .osm 用,spec 裁决 R4)
MINIO_ENDPOINT = os.environ.get("MINIO_ENDPOINT", "minio:9000")
MINIO_ACCESS_KEY = os.environ.get("MINIO_ACCESS_KEY", "minioadmin")
MINIO_SECRET_KEY = os.environ.get("MINIO_SECRET_KEY", "minioadmin")
MINIO_LANELET2_BUCKET = os.environ.get("MINIO_LANELET2_BUCKET", "lanelet2")
```

- [ ] **Step 3: Dockerfile 构建并验证 lanelet2 导入**

构建镜像并验证:
```bash
cd services/map-worker
docker build -t map-worker-m2-5-test ..
docker run --rm map-worker-m2-5-test python -c "import lanelet2; print('lanelet2', lanelet2.__version__); from minio import Minio; print('minio ok')"
```
Expected: 打印 lanelet2 版本与 "minio ok"。

> **若 `import lanelet2` 失败**(缺 .so 动态库,如 `libboost_python`):Dockerfile builder 阶段 `pip install` 前加运行时库(不源码编译 lanelet2 本身):
> ```dockerfile
> RUN apt-get update && apt-get install -y --no-install-recommends \
>     libboost-all-dev libeigen3-dev && rm -rf /var/lib/apt/lists/*
> ```
> 重建重验。若仍失败,记为阻塞,回报(退回 spec 方案 C:C++ 二进制 sidecar,超 MVP)。

- [ ] **Step 4: 提交**

```bash
git add services/map-worker/pyproject.toml services/map-worker/Dockerfile services/map-worker/app/config.py
git commit -m "feat(map-worker): 加 lanelet2/minio 依赖与 MinIO 配置(M2-5 Task 1)"
```

---

### Task 2: 拓扑缝合算法(stitching.py + ADR 5 测试)

**Files:**
- Modify: `services/map-worker/app/coordinates.py`
- Create: `services/map-worker/app/building/__init__.py`
- Create: `services/map-worker/app/building/stitching.py`
- Create: `services/map-worker/app/building/stitching_test.py`

**Interfaces:**
- Consumes: `app/features.py` 的 `ParsedFeature`(id/feature_type/geometry_type/coordinates/properties);`app/geometry.py` 的 `channel_endpoints`/`endpoint_distance`;`app/config.py` 的 `ENDPOINT_TOLERANCE_M`;`app/coordinates.py` 的 `reverse_project`。
- Produces: `StitchedNode`/`StitchedLanelet`/`StitchResult` dataclass;`stitch_channels(features, tolerance=ENDPOINT_TOLERANCE_M)->StitchResult`。后续 osm_writer/verifier/runner 消费。

- [ ] **Step 1: coordinates.py 加占位基准常量**

Modify `services/map-worker/app/coordinates.py`,在 `reverse_project` 定义前追加(spec 裁决 R1):

```python
# 占位经纬度基准(spec 裁决 R1 / ADR-0001 第 67-69/82 行)。
# PointCloudMeta.origin 是 metric 局部原点,无 lat/lon。lat/lon 仅占位但须
# 同份地图内部自洽(反算后可还原 x/y 差异),否则 LocalCartesianProjector
# 投影到同一点产生假阳性连通。固定用 (0,0):cos(0)=1,lat=y/111320,lon=x/111320,
# 不同 (x,y) → 不同 (lat,lon)。赤道无投影奇异,数值最稳。
PLACEHOLDER_ORIGIN_LAT = 0.0
PLACEHOLDER_ORIGIN_LON = 0.0
```

- [ ] **Step 2: 写失败测试(ADR T1-T4 + 反证数据)**

Create `services/map-worker/app/building/stitching_test.py`:

```python
"""stitching 单测:ADR-0001 点名缝合测试(含反证数据)。"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels, StitchedNode, StitchedLanelet


def _channel(fid: str, coords: list, direction: str = "FORWARD") -> ParsedFeature:
    """构造 CHANNEL LineString 夹具。coordinates=[[x,y,z],...]。"""
    return ParsedFeature(
        id=fid, feature_type="CHANNEL", geometry_type="LineString",
        coordinates=coords, properties={"direction": direction},
    )


def test_t1_相同端点不同通道共享同一节点():
    # 两条通道,首尾端点坐标完全一致(不同 operationId/id)
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    # A 的尾点与 B 的首点坐标一致 → 应为同一 node_id
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail == b_head, "端点坐标一致的通道应缝合为同一 node"


def test_t2_端点距离超过容差为不同节点():
    from app.config import ENDPOINT_TOLERANCE_M
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    # B 首点距 A 尾点(10,0) 刚好超过容差
    gap = ENDPOINT_TOLERANCE_M + 0.01
    b = _channel("ch-B", [[10 + gap, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail != b_head, "端点距离超过容差应为不同 node"


def test_t3_三通道端点汇聚一点为一个节点():
    a = _channel("ch-A", [[0, 0, 0], [5, 5, 0]])
    b = _channel("ch-B", [[10, 0, 0], [5, 5, 0]])
    c = _channel("ch-C", [[5, 10, 0], [5, 5, 0]])
    result = stitch_channels([a, b, c])
    # 三条通道的汇聚端点(5,5)应为同一 node
    ends = [
        result.lanelets[0].left_node_ids[-1],
        result.lanelets[1].left_node_ids[-1],
        result.lanelets[2].left_node_ids[-1],
    ]
    assert len(set(ends)) == 1, "三通道汇聚点应为单一 node"


def test_t4_缝合节点坐标取簇内均值():
    # A 尾点 (10,0,0)、B 首点 (10,0.3,0),距离 0.3 ≤ 0.5 容差 → 同簇
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0.3, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    a_tail_id = result.lanelets[0].left_node_ids[-1]
    node = next(n for n in result.nodes if n.node_id == a_tail_id)
    # 簇内均值:X=(10+10)/2=10, Y=(0+0.3)/2=0.15, Z=0
    assert node.local_x == 10.0
    assert abs(node.local_y - 0.15) < 1e-9
    assert node.ele == 0.0


def test_t5反证_关缝合端点不共享():
    # 反证:tolerance=0.0 等价关闭缝合 → 端点各自独立 node
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b], tolerance=0.0)
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail != b_head, "关缝合(tolerance=0)时端点不应共享"
    # 该反证数据在 Task 4 verifier 的 LL2-402 反证测试中复用


def test_both方向生成两个反向配对lanelet():
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]], direction="BOTH")
    result = stitch_channels([a])
    assert len(result.lanelets) == 2
    fwd, rev = result.lanelets
    assert fwd.paired_lanelet_id == rev.lanelet_id
    assert rev.paired_lanelet_id == fwd.lanelet_id
```

- [ ] **Step 3: 运行测试确认失败**

Run: `cd services/map-worker && python -m pytest app/building/stitching_test.py -v`
Expected: FAIL(ModuleNotFoundError / ImportError,stitching.py 尚不存在)。

- [ ] **Step 4: 写 building/__init__.py**

Create `services/map-worker/app/building/__init__.py`(空包标记):
```python
"""map-worker 构建子系统:拓扑缝合 + .osm 生成 + lanelet2 回读验证。"""
```

- [ ] **Step 5: 写 stitching.py 实现**

Create `services/map-worker/app/building/stitching.py`:

```python
"""拓扑缝合(M2-5 最高风险算法,spec 第 5 节)。

收集全部 CHANNEL 端点(首点+尾点)→ 空间聚类(两端点距离 ≤ 容差归为一簇)
→ 每簇分配一个 node id,坐标取簇内均值 → 中间顶点各自独立 node id(不参与
缝合)→ 生成 lanelet 时首尾引用簇的 node id。只缝端点,不缝中间交叉点。
"""
from dataclasses import dataclass, field

from app.config import ENDPOINT_TOLERANCE_M
from app.coordinates import reverse_project, PLACEHOLDER_ORIGIN_LAT, PLACEHOLDER_ORIGIN_LON
from app.features import ParsedFeature
from app.geometry import channel_endpoints, endpoint_distance


@dataclass(frozen=True)
class StitchedNode:
    """缝合后的一个 .osm node。端点簇合并为一个 node,坐标取簇内均值。"""
    node_id: int
    lat: float
    lon: float
    local_x: float
    local_y: float
    ele: float


@dataclass(frozen=True)
class StitchedLanelet:
    """缝合后的一条 lanelet。left/right bound 均引用 node 序列(MVP 无宽度,left=right)。"""
    lanelet_id: int
    direction: str
    left_node_ids: list[int]
    right_node_ids: list[int]
    paired_lanelet_id: int | None = None


@dataclass(frozen=True)
class StitchResult:
    nodes: list[StitchedNode]
    lanelets: list[StitchedLanelet]


def _make_node(node_id: int, x: float, y: float, z: float) -> StitchedNode:
    """用占位基准反算 lat/lon(spec 裁决 R1)。"""
    lat, lon = reverse_project(PLACEHOLDER_ORIGIN_LAT, PLACEHOLDER_ORIGIN_LON, x, y)
    return StitchedNode(node_id=node_id, lat=lat, lon=lon, local_x=x, local_y=y, ele=z)


def _cluster_endpoints(endpoints: list[tuple[float, float, float, str, str]],
                       tolerance: float) -> list[list[int]]:
    """端点聚类(单链聚类)。endpoints 元组:(x,y,z,channel_id,role)。
    返回簇列表,每簇是 endpoints 下标列表。tolerance=0 时每点独立成簇。"""
    n = len(endpoints)
    assigned = [-1] * n
    cluster_id = 0
    for i in range(n):
        if assigned[i] != -1:
            continue
        assigned[i] = cluster_id
        for j in range(i + 1, n):
            if assigned[j] == -1:
                d = endpoint_distance(endpoints[i][:2], endpoints[j][:2])
                if d <= tolerance:
                    assigned[j] = cluster_id
        cluster_id += 1
    clusters: list[list[int]] = [[] for _ in range(cluster_id)]
    for i, c in enumerate(assigned):
        clusters[c].append(i)
    return clusters


def stitch_channels(features: list[ParsedFeature],
                   tolerance: float = ENDPOINT_TOLERANCE_M) -> StitchResult:
    """拓扑缝合(见模块 docstring)。"""
    channels = [f for f in features if f.feature_type == "CHANNEL"]
    # 收集端点:(x,y,z,channel_idx,role='head'|'tail')
    endpoints: list[tuple[float, float, float, int, str]] = []
    for ci, ch in enumerate(channels):
        head, tail = channel_endpoints(ch)  # ((x,y,z),(x,y,z))
        endpoints.append((*head, ci, "head"))
        endpoints.append((*tail, ci, "tail"))

    clusters = _cluster_endpoints(endpoints, tolerance)
    # 每个端点下标 → node_id(簇共享一个 node_id)
    next_node_id = 1
    endpoint_node_id: list[int] = [0] * len(endpoints)
    for cluster in clusters:
        for idx in cluster:
            endpoint_node_id[idx] = next_node_id
        next_node_id += 1

    nodes: list[StitchedNode] = []
    # 簇 node:坐标取簇内端点均值
    for cluster in clusters:
        xs = [endpoints[i][0] for i in cluster]
        ys = [endpoints[i][1] for i in cluster]
        zs = [endpoints[i][2] for i in cluster]
        nid = endpoint_node_id[cluster[0]]
        nodes.append(_make_node(nid, sum(xs)/len(xs), sum(ys)/len(ys), sum(zs)/len(zs)))

    # 中间顶点各自独立 node_id
    # 端点下标按 (channel_idx, role) 索引:channel ci 的 head=2*ci, tail=2*ci+1
    next_lanelet_id = 1001
    lanelets: list[StitchedLanelet] = []
    for ci, ch in enumerate(channels):
        pts = _channel_points(ch)  # 全部顶点 [[x,y,z],...]
        head_nid = endpoint_node_id[2*ci]
        tail_nid = endpoint_node_id[2*ci+1]
        # 中间顶点(去掉首尾)
        mid_node_ids: list[int] = []
        for p in pts[1:-1]:
            nodes.append(_make_node(next_node_id, p[0], p[1], p[2]))
            mid_node_ids.append(next_node_id)
            next_node_id += 1
        bound_ids = [head_nid] + mid_node_ids + [tail_nid]
        direction = ch.properties.get("direction", "FORWARD")
        if direction == "REVERSE":
            bound_ids = list(reversed(bound_ids))
        if direction == "BOTH":
            fwd_id = next_lanelet_id
            rev_id = next_lanelet_id + 1
            lanelets.append(StitchedLanelet(fwd_id, "FORWARD", bound_ids, list(bound_ids), rev_id))
            lanelets.append(StitchedLanelet(rev_id, "REVERSE", list(reversed(bound_ids)), list(reversed(bound_ids)), fwd_id))
            next_lanelet_id += 2
        else:
            lanelets.append(StitchedLanelet(next_lanelet_id, direction, bound_ids, list(bound_ids), None))
            next_lanelet_id += 1
    return StitchResult(nodes=nodes, lanelets=lanelets)


def _channel_points(ch: ParsedFeature) -> list[list[float]]:
    """取 CHANNEL 顶点列表 [[x,y,z],...](LineString coordinates 本即此形)。"""
    return [list(p) for p in ch.coordinates]
```

> **实现注意:** `channel_endpoints` 返回 `((x,y,z),(x,y,z))`(geometry.py 第 92 行)。`endpoint_distance(a,b)` 入参是 2 元组 XY(第 101 行),故传 `endpoints[i][:2]`。若实际签名不符,实施时按 geometry.py 真实签名调整(只读 geometry.py 确认)。

- [ ] **Step 6: 运行测试确认通过**

Run: `cd services/map-worker && python -m pytest app/building/stitching_test.py -v`
Expected: 6 个测试 PASS。

- [ ] **Step 7: 提交**

```bash
git add services/map-worker/app/coordinates.py services/map-worker/app/building/__init__.py services/map-worker/app/building/stitching.py services/map-worker/app/building/stitching_test.py
git commit -m "feat(map-worker): 拓扑缝合算法 stitching.py + ADR 5 测试(M2-5 Task 2)"
```

---

### Task 3: .osm XML 生成(osm_writer.py)

**Files:**
- Create: `services/map-worker/app/building/osm_writer.py`
- Create: `services/map-worker/app/building/osm_writer_test.py`

**Interfaces:**
- Consumes: `StitchResult`/`StitchedNode`/`StitchedLanelet`(Task 2)。
- Produces: `write_osm(result: StitchResult)->str`(UTF-8 XML 字符串)。verifier/runner 消费。

- [ ] **Step 1: 写失败测试**

Create `services/map-worker/app/building/osm_writer_test.py`:

```python
"""osm_writer 单测:生成的 XML 结构合规可解析。"""
import os, sys
import xml.etree.ElementTree as ET
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels
from app.building.osm_writer import write_osm


def _channel(fid, coords, direction="FORWARD"):
    return ParsedFeature(id=fid, feature_type="CHANNEL", geometry_type="LineString",
                        coordinates=coords, properties={"direction": direction})


def test_osm可解析且含节点标签():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]])])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    assert root.tag == "osm"
    assert root.get("version") == "0.6"
    for node in root.findall("node"):
        assert node.get("lat") is not None
        assert node.get("lon") is not None
        tags = {t.get("k"): t.get("v") for t in node.findall("tag")}
        assert "local_x" in tags
        assert "local_y" in tags
        assert "ele" in tags


def test_lanelet含左右bound_member():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]])])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    relations = root.findall("relation")
    assert len(relations) >= 1
    rel = relations[0]
    tags = {t.get("k"): t.get("v") for t in rel.findall("tag")}
    assert tags.get("type") == "lanelet"
    roles = {m.get("role") for m in rel.findall("member")}
    assert "left" in roles
    assert "right" in roles


def test_both方向生成两relation互指adjacent():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]], direction="BOTH")])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    rels = root.findall("relation")
    assert len(rels) == 2
    for rel in rels:
        tags = {t.get("k"): t.get("v") for t in rel.findall("tag")}
        assert "adjacentLeft" in tags or "adjacentRight" in tags
```

- [ ] **Step 2: 运行确认失败**

Run: `cd services/map-worker && python -m pytest app/building/osm_writer_test.py -v`
Expected: FAIL(osm_writer 不存在)。

- [ ] **Step 3: 写 osm_writer.py**

Create `services/map-worker/app/building/osm_writer.py`:

```python
"""手写 .osm XML(不依赖 lanelet2 库,spec 裁决 R2)。

lanelet2 .osm 约定:node/way/relation 均为整数 id。lanelet 的 left/right bound
是 <way>,通过 <relation type="lanelet"> 的 <member role="left"/"right"> 引用。
lat/lon 属性必须存在(防解析器崩);local_x/local_y/ele 作为 node 标签(Autoware 用)。
"""
import xml.etree.ElementTree as ET

from app.building.stitching import StitchResult, StitchedLanelet


def write_osm(result: StitchResult) -> str:
    """生成 .osm XML 字符串。"""
    osm = ET.Element("osm", {"version": "0.6", "generator": "hd-map-studio-map-worker"})
    # node
    for n in result.nodes:
        node = ET.SubElement(osm, "node", {
            "id": str(n.node_id),
            "lat": f"{n.lat:.9f}", "lon": f"{n.lon:.9f}",
        })
        ET.SubElement(node, "tag", {"k": "local_x", "v": f"{n.local_x:.6f}"})
        ET.SubElement(node, "tag", {"k": "local_y", "v": f"{n.local_y:.6f}"})
        ET.SubElement(node, "tag", {"k": "ele", "v": f"{n.ele:.6f}"})
    # way(left/right bound,MVP 中 left=right 同 node 序列)
    way_id = 1001
    # lanelet_id → (left_way_id, right_way_id)
    way_map: dict[int, tuple[int, int]] = {}
    for ll in result.lanelets:
        left_wid = way_id; right_wid = way_id + 1
        way_map[ll.lanelet_id] = (left_wid, right_wid)
        for wid, nids in ((left_wid, ll.left_node_ids), (right_wid, ll.right_node_ids)):
            way = ET.SubElement(osm, "way", {"id": str(wid)})
            for nid in nids:
                ET.SubElement(way, "nd", {"ref": str(nid)})
        way_id += 2
    # relation
    for ll in result.lanelets:
        left_wid, right_wid = way_map[ll.lanelet_id]
        rel = ET.SubElement(osm, "relation", {"id": str(ll.lanelet_id)})
        ET.SubElement(rel, "member", {"type": "way", "ref": str(left_wid), "role": "left"})
        ET.SubElement(rel, "member", {"type": "way", "ref": str(right_wid), "role": "right"})
        ET.SubElement(rel, "tag", {"k": "type", "v": "lanelet"})
        if ll.paired_lanelet_id is not None:
            # BOTH 方向互指(spec 裁决 R3)
            ET.SubElement(rel, "tag", {"k": "adjacentLeft", "v": str(ll.paired_lanelet_id)})
    ET.indent(osm)
    return ET.tostring(osm, encoding="unicode")
```

> **实现注意:** relation id 复用 lanelet_id(避免 id 段冲突;lanelet_id 从 1001 起,way id 也从 1001 起——会与 way 段重叠)。**裁决:relation id 从 5001 起**(避开 node[1..]、way[1001..])。实施时把 `relation id=` 改用独立计数器从 5001 递增,并把 paired_lanelet_id 互指改为指向对方 relation_id(需维护 lanelet_id→relation_id 映射)。计划此处保留调整空间,实现者按"way 1001起、relation 5001起、node 1起"三段不重叠修正。

- [ ] **Step 4: 运行确认通过**

Run: `cd services/map-worker && python -m pytest app/building/osm_writer_test.py -v`
Expected: 3 测试 PASS。

- [ ] **Step 5: 提交**

```bash
git add services/map-worker/app/building/osm_writer.py services/map-worker/app/building/osm_writer_test.py
git commit -m "feat(map-worker): 手写 .osm XML 生成 osm_writer.py(M2-5 Task 3)"
```

---

### Task 4: lanelet2 回读验证(verifier.py + LL2-4xx + 反证)

**Files:**
- Create: `services/map-worker/app/building/verifier.py`
- Create: `services/map-worker/app/building/verifier_test.py`

**Interfaces:**
- Consumes: `StitchResult`(Task 2)、`write_osm`(Task 3)、lanelet2 库。
- Produces: `verify_osm(result, osm_xml)->list[Issue]`。runner 消费(非空=失败不产出)。
- 复用: `app/validation/result.py` 的 `Issue`/`Severity`。

- [ ] **Step 1: 写失败测试(LL2-401/402 + 反证)**

Create `services/map-worker/app/building/verifier_test.py`:

```python
"""verifier 单测:LL2-4xx + ADR 反证(T5)。"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels
from app.building.osm_writer import write_osm
from app.building.verifier import verify_osm


def _channel(fid, coords, direction="FORWARD"):
    return ParsedFeature(id=fid, feature_type="CHANNEL", geometry_type="LineString",
                        coordinates=coords, properties={"direction": direction})


def test_ll2_401_合法osm无issue():
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]]),
                              _channel("ch-B", [[10,0,0],[20,0,0]])])
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert not any(i.code == "LL2-401" for i in issues)


def test_ll2_401_损坏xml有issue():
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]])])
    issues = verify_osm(result, "<osm><not-closed>")
    assert any(i.code == "LL2-401" for i in issues)


def test_ll2_402_缝合后连通无issue():
    # A 尾与 B 首端点一致 → 缝合共享 node → 路由图应连通
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]]),
                              _channel("ch-B", [[10,0,0],[20,0,0]])])
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert not any(i.code == "LL2-402" for i in issues), \
        "端点缝合的通道在路由图中应连通"


def test_t5反证_关缝合ll2_402失败():
    # 反证:tolerance=0.0 关缝合 → A 尾/B 首独立 node → 路由图断开 → LL2-402 触发
    a = _channel("ch-A", [[0,0,0],[10,0,0]])
    b = _channel("ch-B", [[10,0,0],[20,0,0]])
    result = stitch_channels([a, b], tolerance=0.0)
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert any(i.code == "LL2-402" for i in issues), \
        "关缝合时路由图连通性断言必须失败(ADR 反证)"
```

- [ ] **Step 2: 运行确认失败**

Run: `cd services/map-worker && python -m pytest app/building/verifier_test.py -v`
Expected: FAIL(verifier 不存在)。

- [ ] **Step 3: 写 verifier.py**

Create `services/map-worker/app/building/verifier.py`:

```python
"""官方 lanelet2 库回读验证 → LL2-4xx(spec 第 4.3 节)。

生成不用 lanelet2 库(osm_writer 手写);回读才用 lanelet2.io.load +
RoutingGraph。LL2-401 加载无错;LL2-402 路由图连通性与缝合前拓扑一致;
LL2-403/404 Autoware 强制元素静态检查。
"""
import io

import lanelet2

from app.building.stitching import StitchResult
from app.validation.result import Issue, Severity  # 复用既有 Issue 结构


def _issue(code: str, message: str) -> Issue:
    """构造 BLOCKING issue。severity 字面对齐 contracts 枚举。"""
    return Issue(code=code, severity=Severity.BLOCKING, message=message,
                 feature_id=None, anchor=None)


def verify_osm(result: StitchResult, osm_xml: str) -> list[Issue]:
    """回读验证。返回非空 issues 表示 LL2-4xx 失败(调用方不产出文件)。"""
    issues: list[Issue] = []
    # LL2-401:.osm 能被官方库加载
    try:
        projector = lanelet2.projection.LocalCartesianProjector(
            lanelet2.io.Origin(0.0, 0.0))
        loaded = lanelet2.io.load("in-memory.osm", projector, osm_xml)
    except Exception as e:  # 加载/解析异常
        issues.append(_issue("LL2-401", f".osm 加载失败:{e}"))
        return issues

    # LL2-402:路由图连通性与缝合预期一致
    issues.extend(_check_connectivity(result, loaded))

    # LL2-403/404:Autoware 强制元素静态检查(MVP 占位,见 spec 4.3)
    issues.extend(_check_autoware_elements(osm_xml))
    return issues


def _check_connectivity(result: StitchResult, loaded_map) -> list[Issue]:
    """LL2-402:对每对缝合后应连通的 lanelet(共享端点簇 node)断言路由图连通。"""
    issues: list[Issue] = []
    traffic_rules = lanelet2.traffic_rules.create(
        lanelet2.traffic_rules.Locations.Germany,
        lanelet2.traffic_rules.Participants.Vehicle)
    graph = lanelet2.routing.RoutingGraph(loaded_map, traffic_rules)

    # 找出共享端点 node 的 lanelet 对(缝合簇)
    endpoint_nodes: dict[int, list[int]] = {}  # node_id → [lanelet_id]
    for ll in result.lanelets:
        for nid in (ll.left_node_ids[0], ll.left_node_ids[-1]):
            endpoint_nodes.setdefault(nid, []).append(ll.lanelet_id)
    lanelet_by_id = {ll.lanelet_id: ll for ll in result.lanelets}

    for nid, lls in endpoint_nodes.items():
        if len(lls) < 2:
            continue
        # 同一端点 node 的任意两个 lanelet 应路由可达(至少 following 关系)
        for i in range(len(lls)):
            for j in range(len(lls)):
                if i == j:
                    continue
                src = _find_lanelet_in_map(loaded_map, lls[i])
                dst = _find_lanelet_in_map(loaded_map, lls[j])
                if src is None or dst is None:
                    continue
                route = graph.shortestPath(src, dst)
                if route is None:
                    issues.append(_issue("LL2-402",
                        f"缝合端点共享但路由图不连通:lanelet {lls[i]} → {lls[j]}"))
    return issues


def _find_lanelet_in_map(loaded_map, lanelet_id: int):
    """按 id 在加载的 map 中查 lanelet(可能因 relation_id 重映射需调整)。"""
    for ll in loaded_map.laneletLayer:
        if ll.id == lanelet_id:
            return ll
    return None


def _check_autoware_elements(osm_xml: str) -> list[Issue]:
    """LL2-403/404 静态检查(MVP 占位)。

    LL2-403:应含 regulatory_element(spec 4.3:MVP 夹具补最小合规标签)。
    LL2-404:lanelet 应含 turn_direction。
    MVP 阶段若夹具不含,降级为不阻断——但 spec 裁决要求夹具补标签。
    """
    issues: list[Issue] = []
    if 'type="regulatory_element"' not in osm_xml:
        issues.append(_issue("LL2-403", "缺少 regulatory_element(Autoware 强制)"))
    if 'turn_direction' not in osm_xml:
        issues.append(_issue("LL2-404", "lanelet 缺少 turn_direction 标签"))
    return issues
```

> **实现注意(裁决):** 
> 1. `lanelet2.io.load` 的第三参传 osm_xml 字符串:官方 API `load(filename, projector)` 读文件,`load(filename, projector, content)` 接内存字符串(若版本支持)。若 v1.2.3 不支持字符串入参,实施时改为写临时文件后 `load(tmpfile, projector)`。实现者按实际 API 调整,测试断言不变。
> 2. `LocalCartesianProjector` vs `UtmProjector`:占位基准 (0,0) 用 LocalCartesian(局部正交,赤道稳定),不用 UTM(UTM 有带号选择问题)。实现者按 lanelet2 v1.2.3 实际可用 projector 类名调整。
> 3. **LL2-403/404 夹具补标签决策(spec 第 4.3 节)**:MVP 夹具若不含 regulatory_element/turn_direction,LL2-403/404 会触发 issue 导致构建失败。**裁决:osm_writer 在生成 lanelet relation 时追加占位 `turn_direction="straight"` 标签满足 LL2-404;regulatory_element 关系在 Task 7 夹具层补最小合规条目满足 LL2-403。** 故 Task 3 osm_writer 实现时需在 lanelet relation 追加 `turn_direction` tag——若 Task 3 已提交未含,Task 4 实现时回填 Task 3 的 osm_writer(允许跨任务微调,记入裁决)。
> 4. relation_id 重映射(way 1001起/relation 5001起)会影响 `_find_lanelet_in_map` 的 id 比对——实现时确保 stitching 的 lanelet_id 与 osm_writer 的 relation_id 一致(建议 relation_id 直接复用 lanelet_id,但需确保 way id 段不与 relation id 重叠:way 1001-4999、relation 5001+)。

- [ ] **Step 4: 运行确认通过**

Run: `cd services/map-worker && python -m pytest app/building/verifier_test.py -v`
Expected: 4 测试 PASS(含 T5 反证)。

- [ ] **Step 5: 提交**

```bash
git add services/map-worker/app/building/verifier.py services/map-worker/app/building/verifier_test.py services/map-worker/app/building/osm_writer.py
git commit -m "feat(map-worker): lanelet2 回读验证 verifier.py + LL2-4xx + ADR 反证(M2-5 Task 4)"
```

---

### Task 5: sha256 + MinIO 上传(packaging.py)

**Files:**
- Create: `services/map-worker/app/building/packaging.py`
- Create: `services/map-worker/app/building/packaging_test.py`

**Interfaces:**
- Consumes: `app/config.py` 的 MinIO 常量(Task 1);`minio` 库。
- Produces: `compute_sha256(osm_xml)->str`;`upload_osm(osm_xml, snapshot_id, validation_run_id)->str`(返回 `s3://...`)。runner 消费。

- [ ] **Step 1: 写失败测试**

Create `services/map-worker/app/building/packaging_test.py`:

```python
"""packaging 单测:sha256 确定性 + MinIO 上传(集成,需 compose MinIO)。"""
import hashlib, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.building.packaging import compute_sha256, upload_osm, build_minio_client


def test_compute_sha256_与stdlib一致():
    xml = "<osm><node id='1' lat='0' lon='0'/></osm>"
    assert compute_sha256(xml) == hashlib.sha256(xml.encode("utf-8")).hexdigest()
    assert len(compute_sha256(xml)) == 64


def test_upload_osm返回s3uri(monkeypatch):
    # 用 fake client 避免依赖真实 MinIO(单元层)
    class FakeClient:
        def __init__(self): self.put = []
        def put_object(self, bucket, key, data, length, content_type):
            self.put.append((bucket, key, length, content_type))
    fake = FakeClient()
    monkeypatch.setattr("app.building.packaging.build_minio_client", lambda: fake)
    uri = upload_osm("<osm/>", "snap-1", "run-1", client=fake)
    assert uri == "s3://lanelet2/run-1/snap-1.osm"
    assert fake.put[0][0] == "lanelet2"
    assert fake.put[0][1] == "run-1/snap-1.osm"
```

- [ ] **Step 2: 运行确认失败**

Run: `cd services/map-worker && python -m pytest app/building/packaging_test.py -v`
Expected: FAIL(packaging 不存在)。

- [ ] **Step 3: 写 packaging.py**

Create `services/map-worker/app/building/packaging.py`:

```python
"""sha256 + MinIO 上传(spec 裁决 R4)。

map-worker 负责上传 .osm 到 MinIO + 算 sha256,回传 osm_object_key/
lanelet2_sha256,studio-api(M2-6)只持久化。
"""
import hashlib
import io

from minio import Minio

from app.config import (MINIO_ENDPOINT, MINIO_ACCESS_KEY, MINIO_SECRET_KEY,
                        MINIO_LANELET2_BUCKET)


def compute_sha256(osm_xml: str) -> str:
    """sha256(UTF-8 字节) → 64 位小写十六进制(与 studio-api SnapshotSerializer 同口径)。"""
    return hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()


def build_minio_client() -> Minio:
    """构造 MinIO 客户端(单元测试可 monkeypatch 替换为 fake)。"""
    return Minio(MINIO_ENDPOINT, access_key=MINIO_ACCESS_KEY,
                 secret_key=MINIO_SECRET_KEY, secure=False)


def upload_osm(osm_xml: str, snapshot_id: str, validation_run_id: str,
               client: Minio | None = None) -> str:
    """上传 .osm 到 MinIO,返回 s3://{bucket}/{runId}/{snapId}.osm。"""
    if client is None:
        client = build_minio_client()
    object_key = f"{validation_run_id}/{snapshot_id}.osm"
    data = osm_xml.encode("utf-8")
    client.put_object(MINIO_LANELET2_BUCKET, object_key, io.BytesIO(data),
                      length=len(data), content_type="application/xml")
    return f"s3://{MINIO_LANELET2_BUCKET}/{object_key}"
```

- [ ] **Step 4: 运行确认通过**

Run: `cd services/map-worker && python -m pytest app/building/packaging_test.py -v`
Expected: 2 测试 PASS。

- [ ] **Step 5: 提交**

```bash
git add services/map-worker/app/building/packaging.py services/map-worker/app/building/packaging_test.py
git commit -m "feat(map-worker): sha256 + MinIO 上传 packaging.py(M2-5 Task 5)"
```

---

### Task 6: 构建编排 + 模型 + /internal/build 端点

**Files:**
- Create: `services/map-worker/app/building/runner.py`
- Create: `services/map-worker/app/building/runner_test.py`
- Modify: `services/map-worker/app/models.py`
- Modify: `services/map-worker/app/main.py`

**Interfaces:**
- Consumes: `parse_features`(features.py)、`stitch_channels`(T2)、`write_osm`(T3)、`verify_osm`(T4)、`compute_sha256`/`upload_osm`(T5)、`CamelModel`/`PointCloudMeta`(models.py)。
- Produces: `run_build(snapshot_content, point_cloud_meta, validation_run_id)->BuildResult`;`BuildRequest`/`BuildResponse`(models.py);`POST /internal/build` 端点(main.py)。

- [ ] **Step 1: models.py 追加 BuildRequest/BuildResponse**

Modify `services/map-worker/app/models.py`,在 `ValidateResponse` 后追加:

```python
class BuildRequest(CamelModel):
    snapshot_id: UUID
    snapshot_content: dict
    point_cloud_meta: PointCloudMeta
    validation_run_id: UUID


class BuildResponse(CamelModel):
    osm_object_key: str | None = None    # 失败时 None
    lanelet2_sha256: str | None = None   # 失败时 None
    issues: list[Issue] = field(default_factory=list)  # 非空表示 LL2-4xx 失败
```

> **实现注意:** `Issue` 若未在 models.py 导入,从 `app.validation.result` 导入(与 ValidateResponse 一致)。`field` 从 dataclasses 导入(若 CamelModel 是 pydantic BaseModel 则用 `Field(default_factory=list)`,按 models.py 真实基类调整)。

- [ ] **Step 2: 写失败测试(端点集成)**

Create `services/map-worker/app/building/runner_test.py`:

```python
"""runner + /internal/build 端点集成测试。"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from fastapi.testclient import TestClient
from app.main import app
from app.building import runner


def _snapshot_two_connected_channels():
    return {
        "features": [
            {"id":"ch-A","featureType":"CHANNEL","geometryType":"LineString",
             "coordinates":[[0,0,0],[10,0,0]],"properties":{"direction":"FORWARD"}},
            {"id":"ch-B","featureType":"CHANNEL","geometryType":"LineString",
             "coordinates":[[10,0,0],[20,0,0]],"properties":{"direction":"FORWARD"}},
        ],
        "source": {"assetId":"a1","sha256":"x","srid":32650,"origin":{"x":0,"y":0,"z":0}},
    }


def test_build_连通通道返回osmObjectKey和sha256(monkeypatch):
    # 避免真实 MinIO:stub upload_osm
    monkeypatch.setattr(runner, "upload_osm",
                        lambda xml, sid, rid, client=None: f"s3://lanelet2/{rid}/{sid}.osm")
    payload = {
        "snapshotId":"snap-1",
        "snapshotContent": _snapshot_two_connected_channels(),
        "pointCloudMeta":{"srid":32650,"origin":{"x":0,"y":0,"z":0},
                          "sha256":"x","boundingBox":{"minX":0,"minY":0,"minZ":0,
                          "maxX":20,"maxY":0,"maxZ":0}},
        "validationRunId":"run-1",
    }
    client = TestClient(app)
    resp = client.post("/internal/build", json=payload, headers={"x-trace-id":"t1"})
    assert resp.status_code == 200
    body = resp.json()
    assert body["osmObjectKey"] == "s3://lanelet2/run-1/snap-1.osm"
    assert body["lanelet2Sha256"] is not None
    assert len(body["lanelet2Sha256"]) == 64
    assert body["issues"] == []


def test_build_断连通道LL2_402失败不产出(monkeypatch):
    monkeypatch.setattr(runner, "upload_osm",
                        lambda *a, **k: (_ for _ in ()).throw(AssertionError("不应上传")))
    snapshot = {
        "features": [
            {"id":"ch-A","featureType":"CHANNEL","geometryType":"LineString",
             "coordinates":[[0,0,0],[10,0,0]],"properties":{"direction":"FORWARD"}},
            {"id":"ch-B","featureType":"CHANNEL","geometryType":"LineString",
             "coordinates":[[100,0,0],[120,0,0]],"properties":{"direction":"FORWARD"}},  # 孤立
        ],
        "source":{"assetId":"a1","sha256":"x","srid":32650,"origin":{"x":0,"y":0,"z":0}},
    }
    payload = {"snapshotId":"snap-1","snapshotContent":snapshot,
        "pointCloudMeta":{"srid":32650,"origin":{"x":0,"y":0,"z":0},"sha256":"x",
            "boundingBox":{"minX":0,"minY":0,"minZ":0,"maxX":120,"maxY":0,"maxZ":0}},
        "validationRunId":"run-1"}
    client = TestClient(app)
    resp = client.post("/internal/build", json=payload)
    assert resp.status_code == 200
    body = resp.json()
    assert body["osmObjectKey"] is None
    assert body["lanelet2Sha256"] is None
    assert any(i["code"] == "LL2-402" for i in body["issues"])
```

- [ ] **Step 3: 运行确认失败**

Run: `cd services/map-worker && python -m pytest app/building/runner_test.py -v`
Expected: FAIL(runner / 端点不存在)。

- [ ] **Step 4: 写 runner.py**

Create `services/map-worker/app/building/runner.py`:

```python
"""构建编排:解析 → 缝合 → 生成 .osm → 回读验证 → (失败返回 issues) → 上传 + sha256。

失败(issues 非空)时不上传、不返回 osm_object_key/sha256,只返回 issues。
"""
from app.building.osm_writer import write_osm
from app.building.packaging import compute_sha256, upload_osm
from app.building.stitching import stitch_channels
from app.building.verifier import verify_osm
from app.features import parse_features


def run_build(snapshot_content: dict, point_cloud_meta, validation_run_id) -> dict:
    """返回 {osm_object_key, lanelet2_sha256, issues}。issues 非空=失败不产出。"""
    features = parse_features(snapshot_content)
    stitch_result = stitch_channels(features)
    osm_xml = write_osm(stitch_result)
    issues = verify_osm(stitch_result, osm_xml)
    if issues:
        return {"osm_object_key": None, "lanelet2_sha256": None,
                "issues": [_issue_dict(i) for i in issues]}
    sha256 = compute_sha256(osm_xml)
    snapshot_id = snapshot_content.get("source", {}).get("assetId", "unknown")
    osm_object_key = upload_osm(osm_xml, str(snapshot_id), str(validation_run_id))
    return {"osm_object_key": osm_object_key, "lanelet2_sha256": sha256,
            "issues": []}


def _issue_dict(issue) -> dict:
    """Issue → dict(BuildResponse 序列化)。按 Issue 实际字段调整。"""
    return {"code": issue.code, "severity": issue.severity.value
            if hasattr(issue.severity, "value") else issue.severity,
            "message": issue.message, "featureId": getattr(issue, "feature_id", None),
            "anchor": getattr(issue, "anchor", None)}
```

> **实现注意:** `snapshot_id` 从 `snapshot_content.source.assetId` 取——但 BuildRequest 已有 `snapshot_id` 字段(更准)。实施时 `run_build` 改签名接收 `snapshot_id` 参数,用请求传来的而非从 content 推。调整:`run_build(snapshot_content, point_cloud_meta, validation_run_id, snapshot_id)`。main.py 端点传 `req.snapshot_id`。

- [ ] **Step 5: main.py 追加 /internal/build 端点**

Modify `services/map-worker/app/main.py`,在 `/internal/validate` 端点后追加:

```python
@app.post("/internal/build", response_model=BuildResponse)
async def build(request: Request, req: BuildRequest) -> BuildResponse:
    trace_id = request.headers.get("x-trace-id", "unknown")
    result = run_build(req.snapshot_content, req.point_cloud_meta,
                       req.validation_run_id, str(req.snapshot_id))
    return BuildResponse(**result)
```

并在 main.py 顶部 import 处追加:
```python
from app.models import BuildRequest, BuildResponse
from app.building.runner import run_build
```

> **实现注意:** `BuildResponse(**result)` 要求 result 字典键与 BuildResponse 字段(snake_case)对应。若 CamelModel 序列化需 camelCase 输出,由 pydantic alias 处理,内部 `**` 用 snake_case 键。实施时按 models.py 真实结构对齐。

- [ ] **Step 6: 运行确认通过**

Run: `cd services/map-worker && python -m pytest app/building/runner_test.py -v`
Expected: 2 测试 PASS。

- [ ] **Step 7: 跑全量测试确认无回归**

Run: `cd services/map-worker && python -m pytest app/ -v`
Expected: 全部 PASS(含既有 validation 测试)。

- [ ] **Step 8: 提交**

```bash
git add services/map-worker/app/building/runner.py services/map-worker/app/building/runner_test.py services/map-worker/app/models.py services/map-worker/app/main.py
git commit -m "feat(map-worker): 构建编排 runner + /internal/build 端点(M2-5 Task 6)"
```

---

### Task 7: compose 环境变量 + lanelet2 bucket 初始化 + 端到端构建夹具

**Files:**
- Modify: `infra/compose/*.yml`(map-worker service)
- Modify/Create: `docs/fixtures/`(小型构建夹具)
- Test: 容器内真实 /internal/build 端到端

**Interfaces:**
- Consumes: Task 1-6 全部产出。

**前提:** compose MinIO 可用(infra/compose 既有)。

- [ ] **Step 1: compose map-worker 追加 MinIO 环境变量**

Modify map-worker service in `infra/compose/`(找到 map-worker 定义处),environment 段追加:

```yaml
      MINIO_ENDPOINT: http://minio:9000
      MINIO_ACCESS_KEY: ${MINIO_ROOT_USER:-minioadmin}
      MINIO_SECRET_KEY: ${MINIO_ROOT_PASSWORD:-minioadmin}
      MINIO_LANELET2_BUCKET: lanelet2
```

- [ ] **Step 2: 确保 lanelet2 bucket 初始化**

查 infra/compose 是否有 MinIO bucket 初始化(如 minio-init service 或 entrypoint)。若无,新增最小初始化:`mc mb minio/lanelet2`(复用既有 minio-init service,追加 bucket 名)。若 asset-worker 既有 bucket 创建逻辑,在其列表追加 `lanelet2`。

> **裁决:** 若 compose 无 init service 且新增复杂,YAGNI——由 map-worker packaging.py 上传时 `bucket_exists` 检查 + `make_bucket` 兜底(在 upload_osm 前加 `if not client.bucket_exists(bucket): client.make_bucket(bucket)`)。实施时任选其一,优先复用既有 init。

- [ ] **Step 3: 端到端构建测试(真实容器)**

构建并启动 compose:
```bash
cd infra/compose
docker compose up -d --build map-worker minio
```

跑端到端(用真实连通夹具调 /internal/build):
```bash
curl -X POST http://localhost:4001/internal/build \
  -H "Content-Type: application/json" -H "x-trace-id: e2e-1" \
  -d '{"snapshotId":"snap-e2e","validationRunId":"run-e2e",
    "snapshotContent":{"features":[{"id":"ch-A","featureType":"CHANNEL","geometryType":"LineString","coordinates":[[0,0,0],[10,0,0]],"properties":{"direction":"FORWARD"}},{"id":"ch-B","featureType":"CHANNEL","geometryType":"LineString","coordinates":[[10,0,0],[20,0,0]],"properties":{"direction":"FORWARD"}}],"source":{"assetId":"snap-e2e","sha256":"x","srid":32650,"origin":{"x":0,"y":0,"z":0}}},
    "pointCloudMeta":{"srid":32650,"origin":{"x":0,"y":0,"z":0},"sha256":"x","boundingBox":{"minX":0,"minY":0,"minZ":0,"maxX":20,"maxY":0,"maxZ":0}}}'
```
Expected: HTTP 200,响应含 `osmObjectKey: "s3://lanelet2/run-e2e/snap-e2e.osm"`、`lanelet2Sha256`(64位)、`issues: []`。

验证上传物存在:
```bash
docker compose exec minio mc cat local/lanelet2/run-e2e/snap-e2e.osm | head
```
Expected: 输出 .osm XML。

- [ ] **Step 4: 停 compose**

```bash
cd infra/compose && docker compose stop map-worker minio
```

- [ ] **Step 5: 提交**

```bash
git add infra/compose/ docs/fixtures/
git commit -m "feat(infra): map-worker MinIO 环境变量 + lanelet2 bucket + 端到端构建夹具(M2-5 Task 7)"
```

---

## 完成后

- 更新 `docs/implementation-status.md`:M2-5 行 + 详情章节(缝合算法/回读验证/反证结果)。
- 跑全量测试:`cd services/map-worker && python -m pytest app/ -v`。
- 全分支审查(subagent-driven-development 的 final review,opus)。
- 退出门槛核对:ADR 5 缝合测试(T1-T5 含反证)全过 + lanelet2 回读在容器内可运行 + /internal/build 端点端到端连通夹具产出 .osm。

## Self-Review

**1. Spec coverage:**
- 缝合算法(spec 4.1)→ Task 2 ✓
- osm 生成(spec 4.2)→ Task 3 ✓
- 回读验证 LL2-4xx(spec 4.3)→ Task 4 ✓
- sha256 + MinIO(spec 4.4)→ Task 5 ✓
- 编排 + 端点(spec 4.5-4.7)→ Task 6 ✓
- 测试矩阵 5 测试(spec 6.1)→ Task 2 T1-T4 + Task 4 T5 反证 ✓
- 依赖与容器(spec 7)→ Task 1 + Task 7 ✓

**2. Placeholder scan:** 无 TBD/TODO。待核实项以"实现注意/裁决"形式给出明确处置(非 placeholder)。

**3. Type consistency:** `StitchedNode`/`StitchedLanelet`/`StitchResult`/`stitch_channels` 签名在 Task 2 定义,Task 3/4/5/6 引用一致;`BuildRequest`/`BuildResponse`/`run_build` 在 Task 6 定义,端点消费一致。`write_osm`/`verify_osm`/`compute_sha256`/`upload_osm` 签名跨任务一致。

**4. 已知跨任务微调(裁决记录):**
- Task 3 osm_writer relation_id 与 way_id 段重叠 → Task 3 Step 3 实现注意已指示"relation 5001起、way 1001起、node 1起"三段不重叠修正。Task 4 `_find_lanelet_in_map` 的 id 比对依赖此一致性。
- Task 4 LL2-403/404 要求 osm_writer 生成 turn_direction 标签 + 夹具补 regulatory_element → Task 4 Step 3 裁决已指示回填 Task 3 的 osm_writer(跨任务微调,允许)。
- Task 6 run_build 的 snapshot_id 来源 → Step 4 实现注意指示改签名接收 snapshot_id 参数(用请求字段,不从 content 推)。
