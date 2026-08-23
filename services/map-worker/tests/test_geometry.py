"""geometry.py shapely 封装测试。"""
from app.geometry import (
    points_of, length_m, is_self_intersecting, is_closed, has_adjacent_duplicates,
    is_within_bbox, feature_centroid, segment_midpoint,
    channel_endpoints, endpoint_distance, nearest_channel_distance,
    segment_intersects_zone,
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
    # 闭合多边形至少 4 点(3 顶点 + 闭合点),首尾一致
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
    # Polygon 嵌套坐标,feature_centroid 必须先取外环
    ring = [[0, 0, 0], [10, 0, 0], [10, 10, 0], [0, 10, 0], [0, 0, 0]]
    f = ParsedFeature("id", "ZONE", "Polygon", [ring], {})
    cx, cy, _ = feature_centroid(f)
    assert cx == 5.0 and cy == 5.0


def test_segment_midpoint():
    assert segment_midpoint([0, 0, 0], [4, 0, 2]) == (2.0, 0.0, 1.0)


def test_channel_endpoints_returns_first_and_last():
    ch = ParsedFeature("f1", "CHANNEL", "LineString",
                      [[0, 0, 0], [5, 5, 0], [10, 0, 0]], {})
    first, last = channel_endpoints(ch)
    assert first == (0, 0, 0)
    assert last == (10, 0, 0)


def test_endpoint_distance_xy():
    assert endpoint_distance((0, 0, 0), (3, 4, 0)) == 5.0  # 3-4-5


def test_nearest_channel_distance_point_on_line():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]], {})
    d = nearest_channel_distance((5, 0, 0), [ch])
    assert d == 0.0


def test_nearest_channel_distance_point_off_line():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]], {})
    d = nearest_channel_distance((5, 3, 0), [ch])
    assert d == 3.0


def test_nearest_channel_distance_no_channels():
    assert nearest_channel_distance((5, 5, 0), []) == float("inf")


def test_segment_intersects_zone_crossing():
    ch_coords = [[0, -5, 0], [0, 5, 0]]  # 穿过正方形禁行区
    zone_ring = [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]
    assert segment_intersects_zone(ch_coords, zone_ring) is True


def test_segment_intersects_zone_outside():
    ch_coords = [[10, 10, 0], [20, 10, 0]]  # 在禁行区外
    zone_ring = [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]
    assert segment_intersects_zone(ch_coords, zone_ring) is False
