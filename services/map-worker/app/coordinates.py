"""lat/lon 反算的唯一实现(约束 1,ADR-0001 第 2 节踩坑记录)。

公式(ADR-0001 已实测):
  lat = origin_lat + y / 111320
  lon = origin_lon + x / (111320 * cos(origin_lat))

占位 lat/lon 不能全填相同值,否则所有点投影重合产生假阳性连通。
校验与构建都从这里导入,不允许各自实现(约束 1)。
"""
import math

from app.config import METERS_PER_DEGREE_LAT


def reverse_project(origin_lat: float, origin_lon: float, x: float, y: float) -> tuple[float, float]:
    """局部坐标 (x,y) → 占位经纬度 (lat, lon),保证不同点不退化重合。"""
    lat = origin_lat + y / METERS_PER_DEGREE_LAT
    lon = origin_lon + x / (METERS_PER_DEGREE_LAT * math.cos(math.radians(origin_lat)))
    return lat, lon
