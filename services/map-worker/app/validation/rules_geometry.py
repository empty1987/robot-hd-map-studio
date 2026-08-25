"""GEO-1xx 三维几何规则(规格第 153-162 行)。

GEO-101 顶点数达标(按几何类型:LineString≥2,ZONE/Polygon≥3,Point≥1):BLOCKING
GEO-102 相邻顶点不重复(零长度线段):BLOCKING
GEO-103 ZONE 多边形不自交:BLOCKING
GEO-104 ZONE 闭合:BLOCKING
GEO-105 对象落在点云包围盒范围内:WARNING
GEO-106 CHANNEL 总长度 ≥ 阈值(默认 1.0m):BLOCKING
"""
from app.config import (
    CHANNEL_FACILITY_MIN_VERTICES, ZONE_MIN_VERTICES, CHANNEL_MIN_LENGTH_M,
    POINT_MIN_VERTICES,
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

        # GEO-101: 顶点数阈值按几何类型(ZONE 3 / LineString 2 / Point 1)
        gt = f.geometry_type
        if gt == "Polygon":
            min_v = ZONE_MIN_VERTICES
        elif gt == "Point":
            min_v = POINT_MIN_VERTICES
        else:
            min_v = CHANNEL_FACILITY_MIN_VERTICES
        if len(pts) < min_v:
            # 顶点不足时 shapely 无法构造几何体(LineString 需 ≥2 点,
            # Polygon 线环需 ≥4 点),手算可用点的均值作为锚点
            if pts:
                cx = sum(p[0] for p in pts) / len(pts)
                cy = sum(p[1] for p in pts) / len(pts)
                cz = sum(p[2] if len(p) > 2 else 0.0 for p in pts) / len(pts)
            else:
                cx, cy, cz = 0.0, 0.0, 0.0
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
