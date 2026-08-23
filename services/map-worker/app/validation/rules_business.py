"""BIZ-3xx 业务安全规则(规格第 176-188 行,全部 BLOCKING)。

BIZ-301:至少一个 DOCK 标记 isLocalizationAnchor(ADR-0001 第 4 节:定位链路起点)
BIZ-302:定位锚点唯一(多个报问题)
BIZ-303:CHANNEL 限速 0 < v ≤ 上限(上限 18km/h,基于机器人最高 5m/s)
BIZ-304:CHANNEL 不穿过 NO_GO_ZONE(几何相交判定;其余 ZONE 类型不参与)

约束 9:规则输入全部来自 snapshot 解析出的 features,不连库。
"""
from app.config import CHANNEL_SPEED_LIMIT_MAX_KPH, CHANNEL_SPEED_LIMIT_MIN_KPH
from app.features import ParsedFeature
from app.geometry import points_of, segment_intersects_zone, feature_centroid
from app.validation.result import Issue, Severity
from shapely.geometry import LineString, Polygon


def run_business_rules(features: list[ParsedFeature],
                       bbox_center: tuple[float, float, float]) -> list[Issue]:
    """运行全部 BIZ-3xx 规则,返回 Issue 列表。

    bbox_center:点云包围盒中心,BIZ-301 跨对象问题的锚点(非任何单个 feature)。
    """
    docks = [f for f in features if f.feature_type == "DOCK"]
    channels = [f for f in features if f.feature_type == "CHANNEL"]
    no_go_zones = [f for f in features
                   if f.feature_type == "ZONE"
                   and f.properties.get("zoneType") == "NO_GO_ZONE"]

    issues: list[Issue] = []
    issues += _biz_301_anchor_exists(docks, bbox_center)
    issues += _biz_302_anchor_unique(docks)
    issues += _biz_303_channel_speed(channels)
    issues += _biz_304_channels_cross_no_go(channels, no_go_zones)
    return issues


def _biz_301_anchor_exists(docks: list[ParsedFeature],
                            bbox_center: tuple[float, float, float]) -> list[Issue]:
    """至少一个 DOCK 的 isLocalizationAnchor=true,否则报 BIZ-301(跨对象,无 featureId)。"""
    has_anchor = any(d.properties.get("isLocalizationAnchor") is True for d in docks)
    if not has_anchor:
        return [Issue(
            code="BIZ-301", severity=Severity.BLOCKING,
            message="缺少定位锚点(至少一个 DOCK 需标记 isLocalizationAnchor)",
            anchor=bbox_center, feature_id=None)]
    return []


def _biz_302_anchor_unique(docks: list[ParsedFeature]) -> list[Issue]:
    """定位锚点唯一,多个报 BIZ-302(每个锚点各报一问题,锚点=各锚点坐标)。"""
    anchors = [d for d in docks if d.properties.get("isLocalizationAnchor") is True]
    if len(anchors) <= 1:
        return []
    issues = []
    for d in anchors:
        coord = d.coordinates[0] if d.coordinates else (0, 0, 0)
        issues.append(Issue(
            code="BIZ-302", severity=Severity.BLOCKING,
            message=f"定位锚点不唯一(检测到 {len(anchors)} 个)",
            anchor=tuple(coord), feature_id=d.id))
    return issues


def _biz_303_channel_speed(channels: list[ParsedFeature]) -> list[Issue]:
    """CHANNEL 限速 0 < v ≤ 上限,缺失/非数值/越界报 BIZ-303。锚点=通道几何中心。"""
    issues = []
    for ch in channels:
        v = ch.properties.get("speedLimitKph")
        if v is None or not isinstance(v, (int, float)):
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="BIZ-303", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 限速缺失或非数值",
                anchor=(cx, cy, cz), feature_id=ch.id))
            continue
        # bool 是 int 子类,显式排除(True/False 不应作为限速)
        if isinstance(v, bool) or not (CHANNEL_SPEED_LIMIT_MIN_KPH < v <= CHANNEL_SPEED_LIMIT_MAX_KPH):
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="BIZ-303", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 限速 {v} 超出合法范围 (0, {CHANNEL_SPEED_LIMIT_MAX_KPH}]",
                anchor=(cx, cy, cz), feature_id=ch.id))
    return issues


def _biz_304_channels_cross_no_go(channels: list[ParsedFeature],
                                   no_go_zones: list[ParsedFeature]) -> list[Issue]:
    """CHANNEL 折线不得穿过 NO_GO_ZONE,相交报 BIZ-304(锚点=相交段中点)。"""
    if not no_go_zones:
        return []
    issues = []
    for ch in channels:
        ch_coords = points_of(ch)
        if len(ch_coords) < 2:
            continue
        for zone in no_go_zones:
            ring = points_of(zone)
            if not segment_intersects_zone(ch_coords, ring):
                continue
            # 相交段中点:取 shapely intersection 质心近似
            anchor = _intersection_centroid(ch_coords, ring)
            issues.append(Issue(
                code="BIZ-304", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 穿过禁行区 {zone.id}",
                anchor=anchor, feature_id=ch.id))
    return issues


def _intersection_centroid(ch_coords: list, zone_ring: list) -> tuple[float, float, float]:
    """取相交几何质心作为锚点(规格:相交段中点)。

    segment_intersects_zone 已判 True,此处求相交几何质心;
    相交为空时兜底取通道质心(理论上不应发生)。
    """
    ring = zone_ring[:-1] if zone_ring[0] == zone_ring[-1] else zone_ring
    line = LineString([(c[0], c[1]) for c in ch_coords])
    poly = Polygon([(c[0], c[1]) for c in ring])
    inter = line.intersection(poly)
    if inter.is_empty:
        # 不应发生(segment_intersects_zone 已判 True),兜底取通道质心
        cx = sum(c[0] for c in ch_coords) / len(ch_coords)
        cy = sum(c[1] for c in ch_coords) / len(ch_coords)
        cz = sum(c[2] if len(c) > 2 else 0.0 for c in ch_coords) / len(ch_coords)
        return (cx, cy, cz)
    c = inter.centroid
    cz = sum(c2[2] if len(c2) > 2 else 0.0 for c2 in ch_coords) / len(ch_coords)
    return (c.x, c.y, cz)
