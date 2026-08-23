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
    """多边形首尾点是否一致(闭合)。

    闭合多边形至少 4 点(3 顶点 + 闭合点)且首尾一致。
    """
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
