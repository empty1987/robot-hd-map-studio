"""配置项:所有规则阈值默认值集中于此,不硬编码在规则函数体内(约束 3)。"""
import os

# 端点容差:校验(TOPO-201)与构建(缝合)共用同一常量(约束 2),默认 0.5m
ENDPOINT_TOLERANCE_M = float(os.environ.get("MAP_WORKER_ENDPOINT_TOLERANCE_M", "0.5"))

# 几何规则阈值
CHANNEL_FACILITY_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_CF", "2"))
ZONE_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_ZONE", "3"))
POINT_MIN_VERTICES = 1  # Point 几何(DOCK/WAYPOINT)只需 1 个顶点,硬编码无配置必要
CHANNEL_MIN_LENGTH_M = float(os.environ.get("MAP_WORKER_MIN_CHANNEL_LENGTH", "1.0"))

# TOPO-203/204:任务点/停靠点到最近通道的最大距离(规格默认 3.0m)
WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M = float(os.environ.get("MAP_WORKER_WAYPOINT_CHANNEL_DIST", "3.0"))
DOCK_TO_CHANNEL_MAX_DISTANCE_M = float(os.environ.get("MAP_WORKER_DOCK_CHANNEL_DIST", "3.0"))

# BIZ-303:CHANNEL 限速合法范围 0 < v ≤ 上限。
# 上限基于低速保安机器人最高速度 5 m/s(=18 km/h),地图限速不得超过机器人能跑的速度。
# 待产品最终确认;规则逻辑与阈值无关,改此值即可。
CHANNEL_SPEED_LIMIT_MAX_KPH = float(os.environ.get("MAP_WORKER_CHANNEL_SPEED_MAX_KPH", "18.0"))
CHANNEL_SPEED_LIMIT_MIN_KPH = 0.0  # 规格写死 0 < v,下限固定为 0(不含)

# 占位 lat/lon 反算基准(从快照 source.origin 取,非全局 env)
# 这里只放反算用到的地球半径常数
METERS_PER_DEGREE_LAT = 111320.0

# MinIO 配置(map-worker 上传 .osm 用,spec 裁决 R4)
MINIO_ENDPOINT = os.environ.get("MINIO_ENDPOINT", "minio:9000")
MINIO_ACCESS_KEY = os.environ.get("MINIO_ACCESS_KEY", "minioadmin")
MINIO_SECRET_KEY = os.environ.get("MINIO_SECRET_KEY", "minioadmin")
MINIO_LANELET2_BUCKET = os.environ.get("MINIO_LANELET2_BUCKET", "lanelet2")
