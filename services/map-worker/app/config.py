"""配置项:所有规则阈值默认值集中于此,不硬编码在规则函数体内(约束 3)。"""
import os

# 端点容差:校验(TOPO-201)与构建(缝合)共用同一常量(约束 2),默认 0.5m
ENDPOINT_TOLERANCE_M = float(os.environ.get("MAP_WORKER_ENDPOINT_TOLERANCE_M", "0.5"))

# 几何规则阈值
CHANNEL_FACILITY_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_CF", "2"))
ZONE_MIN_VERTICES = int(os.environ.get("MAP_WORKER_MIN_VERTICES_ZONE", "3"))
CHANNEL_MIN_LENGTH_M = float(os.environ.get("MAP_WORKER_MIN_CHANNEL_LENGTH", "1.0"))

# 占位 lat/lon 反算基准(从快照 source.origin 取,非全局 env)
# 这里只放反算用到的地球半径常数
METERS_PER_DEGREE_LAT = 111320.0
