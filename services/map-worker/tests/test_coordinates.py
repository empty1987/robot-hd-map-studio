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
