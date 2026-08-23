"""GeoJSON 解析 → 内部几何模型。

不引入外部 GeoJSON 库:Point/LineString/Polygon 坐标结构简单,手写解析无歧义。
快照根对象:{schemaVersion, revisionId, source, features, relations}(键字典序)。
"""
import json
from dataclasses import dataclass, field


@dataclass(frozen=True)
class ParsedFeature:
    id: str
    feature_type: str
    geometry_type: str
    coordinates: list  # Point→[[x,y,z]] 统一为外层 list;LineString→[[x,y,z],...];Polygon→[[[x,y,z],...]]
    properties: dict = field(default_factory=dict)


def _load(snapshot_content: str) -> dict:
    try:
        return json.loads(snapshot_content)
    except json.JSONDecodeError as e:
        raise ValueError(f"快照 JSON 解析失败: {e}") from e


def parse_source(snapshot_content: str) -> dict:
    """解析快照 source 段(assetId/sha256/srid/origin)。"""
    return _load(snapshot_content)["source"]


def parse_features(snapshot_content: str) -> list[ParsedFeature]:
    """解析快照 features 数组 → ParsedFeature 列表。

    Point coordinates [x,y,z] 统一包成 [[x,y,z]] 与 LineString 同构,便于规则处理。
    """
    data = _load(snapshot_content)
    result = []
    for f in data.get("features", []):
        geo = f["geometry"]
        coords = geo["coordinates"]
        if geo["type"] == "Point":
            coords = [coords]  # [x,y,z] → [[x,y,z]]
        result.append(ParsedFeature(
            id=f["id"],
            feature_type=f["featureType"],
            geometry_type=geo["type"],
            coordinates=coords,
            properties=f.get("properties", {}),
        ))
    return result
