"""拓扑缝合(M2-5 最高风险算法,spec 第 5 节)。

收集全部 CHANNEL 端点(首点+尾点)→ 空间聚类(两端点距离 ≤ 容差归为一簇)
→ 每簇分配一个 node id,坐标取簇内均值 → 中间顶点各自独立 node id(不参与
缝合)→ 生成 lanelet 时首尾引用簇的 node id。只缝端点,不缝中间交叉点。

ID 分段(三段不重叠,便于 Task 4 verifier 按 lanelet_id 在 lanelet2 map 中比对):
  - node id:1 起
  - way id:1001 起(Task 3 osm_writer 用)
  - lanelet_id:5001 起
"""
from dataclasses import dataclass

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
    返回簇列表,每簇是 endpoints 下标列表。tolerance=0 时每点独立成簇。

    注意:tolerance<=0 视为"关闭缝合"(每点独立成簇),即使两点坐标完全相同
    (距离 0)也不合并——这是 ADR-0001 反证测试 T5 要求的语义(doctstring 原文
    "tolerance=0 时每点独立成簇")。若用 `d <= tolerance` 且 tolerance=0,
    坐标完全相同的端点(距离 0)仍会满足 0<=0 而被合并,与 T5 冲突。故在此
    显式短路。"""
    n = len(endpoints)
    if tolerance <= 0:
        # 关闭缝合:每点独立成簇(T5 反证语义)
        return [[i] for i in range(n)]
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
    # lanelet_id 从 5001 起(R-SCAN-1 裁决:与 node/way id 三段不重叠)
    next_lanelet_id = 5001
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
