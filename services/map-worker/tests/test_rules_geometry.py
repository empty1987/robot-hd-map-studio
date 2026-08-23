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
