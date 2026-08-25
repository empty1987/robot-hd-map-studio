"""TOPO-2xx 拓扑规则(规格第 164-173 行,全部 BLOCKING)。

TOPO-201:通道端点连通性(端点在容差内应相连,孤立端点报问题)
TOPO-202:孤立通道(不与任何其他通道相连)
TOPO-203:WAYPOINT 到最近通道距离 ≤ 阈值
TOPO-204:DOCK 到最近通道距离 ≤ 阈值

设计:只看 features 几何,不消费 relations(见计划 Task 4 设计说明)。
约束 2:TOPO-201 容差与 M2-5 stitching.py 共用 ENDPOINT_TOLERANCE_M。
约束 9:规则输入全部来自 snapshot 解析出的 features,不连库。
"""
from app.config import (
    ENDPOINT_TOLERANCE_M, WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M,
    DOCK_TO_CHANNEL_MAX_DISTANCE_M,
)
from app.features import ParsedFeature
from app.geometry import (
    channel_endpoints, endpoint_distance, nearest_channel_distance,
    feature_centroid, segment_midpoint,
)
from app.validation.result import Issue, Severity


def run_topology_rules(features: list[ParsedFeature]) -> list[Issue]:
    """运行全部 TOPO-2xx 规则,返回 Issue 列表。签名风格与 run_geometry_rules 一致。"""
    channels = [f for f in features if f.feature_type == "CHANNEL"]
    issues: list[Issue] = []

    issues += _topo_201_endpoint_connectivity(channels)
    issues += _topo_202_isolated_channels(channels)
    issues += _topo_203_waypoints_to_channels(features, channels)
    issues += _topo_204_docks_to_channels(features, channels)
    return issues


def _topo_201_endpoint_connectivity(channels: list[ParsedFeature]) -> list[Issue]:
    """每个端点检查容差内是否有其他通道的端点配对,孤立端点报 TOPO-201。

    锚点取该孤立端点与最近其他端点的中点(若存在),否则取端点本身。
    单条通道时无"其他通道"可连通,端点孤立判定无意义,直接返回(避免误报)。
    """
    # 单条通道:没有可连通的其他通道,端点不可能"孤立",跳过
    if len(channels) < 2:
        return []
    # 收集所有端点:(feature_id, which_end, coords)
    endpoints = []
    for ch in channels:
        if len(ch.coordinates) < 2:
            continue  # 顶点不足 GEO-101 已覆盖
        first, last = channel_endpoints(ch)
        endpoints.append((ch.id, "first", first))
        endpoints.append((ch.id, "last", last))

    issues = []
    for i, (fid, which, ep) in enumerate(endpoints):
        # 找最近的来自其他通道的端点
        nearest = None
        nearest_d = float("inf")
        for j, (ofid, _, oep) in enumerate(endpoints):
            if i == j or fid == ofid:
                continue
            d = endpoint_distance(ep, oep)
            if d < nearest_d:
                nearest_d = d
                nearest = oep
        if nearest_d > ENDPOINT_TOLERANCE_M:
            # 孤立端点;锚点取该端点与最近其他端点的中点(若存在),否则取自身
            anchor = segment_midpoint(ep, nearest) if nearest is not None else ep
            issues.append(Issue(
                code="TOPO-201", severity=Severity.BLOCKING,
                message=f"通道 {fid} 端点孤立(最近端点距离 {nearest_d:.2f}m > 容差 {ENDPOINT_TOLERANCE_M}m)",
                anchor=anchor, feature_id=fid))
    return issues


def _topo_202_isolated_channels(channels: list[ParsedFeature]) -> list[Issue]:
    """不与任何其他通道端点相连的通道报 TOPO-202。锚点取通道几何中心。

    单条通道构成完整(规模为 1)的网络,无"其他通道"可孤立,直接返回(避免误报)。
    """
    # 单条通道:本身就是整个通道网络,不存在孤立,跳过
    if len(channels) < 2:
        return []
    issues = []
    for ch in channels:
        if len(ch.coordinates) < 2:
            continue
        first, last = channel_endpoints(ch)
        connected = False
        for other in channels:
            if other.id == ch.id:
                continue
            if len(other.coordinates) < 2:
                continue
            ofirst, olast = channel_endpoints(other)
            for ep in (first, last):
                for oep in (ofirst, olast):
                    if endpoint_distance(ep, oep) <= ENDPOINT_TOLERANCE_M:
                        connected = True
                        break
                if connected:
                    break
            if connected:
                break
        if not connected:
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="TOPO-202", severity=Severity.BLOCKING,
                message=f"孤立通道 {ch.id}(不与任何其他通道相连)",
                anchor=(cx, cy, cz), feature_id=ch.id))
    return issues


def _topo_203_waypoints_to_channels(features: list[ParsedFeature], channels: list[ParsedFeature]) -> list[Issue]:
    """WAYPOINT 到最近通道距离超过阈值报 TOPO-203。锚点取任务点坐标。"""
    issues = []
    for f in features:
        if f.feature_type != "WAYPOINT":
            continue
        coord = f.coordinates[0] if f.coordinates else (0, 0, 0)
        d = nearest_channel_distance(coord, channels)
        if d > WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M:
            issues.append(Issue(
                code="TOPO-203", severity=Severity.BLOCKING,
                message=f"任务点 {f.id} 距最近通道 {d:.2f}m > {WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M}m",
                anchor=tuple(coord), feature_id=f.id))
    return issues


def _topo_204_docks_to_channels(features: list[ParsedFeature], channels: list[ParsedFeature]) -> list[Issue]:
    """DOCK 到最近通道距离超过阈值报 TOPO-204。锚点取停靠点坐标。"""
    issues = []
    for f in features:
        if f.feature_type != "DOCK":
            continue
        coord = f.coordinates[0] if f.coordinates else (0, 0, 0)
        d = nearest_channel_distance(coord, channels)
        if d > DOCK_TO_CHANNEL_MAX_DISTANCE_M:
            issues.append(Issue(
                code="TOPO-204", severity=Severity.BLOCKING,
                message=f"停靠点 {f.id} 距最近通道 {d:.2f}m > {DOCK_TO_CHANNEL_MAX_DISTANCE_M}m",
                anchor=tuple(coord), feature_id=f.id))
    return issues
