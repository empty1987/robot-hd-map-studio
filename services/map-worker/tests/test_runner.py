"""runner 编排测试:INPUT→GEO→聚合。"""
import json

from app.validation.runner import run_validation
from app.models import PointCloudMeta, Origin, BoundingBox

META = PointCloudMeta(
    srid=4547, origin=Origin(x=0.0, y=0.0, z=0.0), sha256="abc123",
    bounding_box=BoundingBox(minX=-100, minY=-100, minZ=0, maxX=100, maxY=100, maxZ=50),
)


def _snap(features=None, sha256="abc123", origin=None):
    origin = origin or {"x": 0.0, "y": 0.0, "z": 0.0}
    return json.dumps({
        "schemaVersion": "1.0",
        "revisionId": "11111111-1111-1111-1111-111111111111",
        "source": {"pointCloudAssetId": "a", "pointCloudSha256": sha256, "srid": 4547, "origin": origin},
        "features": features or [],
        "relations": [],
    }, sort_keys=True)


def test_clean_snapshot_no_issues():
    # 干净的 CHANNEL + 锚点 DOCK,无问题(M2-3 四层规则全通过)
    snap = _snap(features=[
        {"id": "f1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
         "properties": {"speedLimitKph": 10}},
        {"id": "d1", "featureType": "DOCK",
         "geometry": {"type": "Point", "coordinates": [5, 1, 0]},
         "properties": {"isLocalizationAnchor": True}},
    ])
    resp = run_validation(snap, META)
    assert resp.issues == []
    assert resp.summary.blocking_count == 0


def test_input_001_propagates():
    # sha256 缺失 → INPUT-001 BLOCKING,汇总正确
    # 附带锚点 DOCK + 近通道(带限速)使 BIZ/TOPO 层不触发,聚焦 INPUT-001 单一断言
    snap = _snap(sha256="", features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
         "properties": {"speedLimitKph": 10}},
        {"id": "d1", "featureType": "DOCK",
         "geometry": {"type": "Point", "coordinates": [5, 1, 0]},
         "properties": {"isLocalizationAnchor": True}},
    ])
    resp = run_validation(snap, META)
    assert any(i.code == "INPUT-001" for i in resp.issues)
    assert resp.summary.blocking_count == 1
    assert resp.summary.by_layer["INPUT"] == 1


def test_geo_106_propagates_with_feature_id():
    # CHANNEL 过短 → GEO-106,带 featureId
    snap = _snap(features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [0.5, 0, 0]]},
        "properties": {},
    }])
    resp = run_validation(snap, META)
    geo106 = [i for i in resp.issues if i.code == "GEO-106"]
    assert len(geo106) == 1
    assert geo106[0].feature_id == "f1"
    assert resp.summary.by_layer["GEO"] == 1


def test_multiple_issues_aggregated():
    # INPUT-001 + GEO-106 同时出现
    # 附带锚点 DOCK + 通道限速,使 BIZ 层不触发,聚焦 INPUT+GEO 两层聚合
    snap = _snap(sha256="", features=[
        {"id": "f1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [0.5, 0, 0]]},
         "properties": {"speedLimitKph": 10}},
        {"id": "d1", "featureType": "DOCK",
         "geometry": {"type": "Point", "coordinates": [0.25, 1, 0]},
         "properties": {"isLocalizationAnchor": True}},
    ])
    resp = run_validation(snap, META)
    assert resp.summary.blocking_count == 2
    assert resp.summary.by_layer["INPUT"] == 1
    assert resp.summary.by_layer["GEO"] == 1


def test_input_anchor_is_bbox_center():
    # INPUT-001 锚点 = 包围盒中心 ((minX+maxX)/2, (minY+maxY)/2, (minZ+maxZ)/2)
    snap = _snap(sha256="")
    resp = run_validation(snap, META)
    issue = next(i for i in resp.issues if i.code == "INPUT-001")
    assert issue.anchor.x == 0.0  # (-100+100)/2
    assert issue.anchor.y == 0.0  # (-100+100)/2
    assert issue.anchor.z == 25.0  # (0+50)/2


def test_topo_201_propagates_to_response():
    """两条断开通道 → TOPO-201 进入响应,by_layer["TOPO"] 累加。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [5, 0, 0]]}, "properties": {"speedLimitKph": 10}},
        {"id": "c2", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[100, 0, 0], [110, 0, 0]]}, "properties": {"speedLimitKph": 10}},
    ])
    resp = run_validation(snap, META)
    assert any(i.code == "TOPO-201" for i in resp.issues)
    assert resp.summary.by_layer["TOPO"] >= 1


def test_biz_304_propagates_with_summary():
    """通道穿过禁行区 → BIZ-304 阻断,blocking_count 累加,by_layer["BIZ"] >= 1。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, -5, 0], [0, 5, 0]]}, "properties": {"speedLimitKph": 10}},
        {"id": "z1", "featureType": "ZONE",
         "geometry": {"type": "Polygon", "coordinates": [[[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]]},
         "properties": {"zoneType": "NO_GO_ZONE", "enabled": True, "speedLimitKph": None}},
    ])
    resp = run_validation(snap, META)
    assert any(i.code == "BIZ-304" for i in resp.issues)
    assert resp.summary.blocking_count >= 1
    assert resp.summary.by_layer["BIZ"] >= 1


def test_full_clean_map_no_issues():
    """干净地图:单通道+单锚点 DOCK+近通道 WAYPOINT,所有规则通过。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
         "properties": {"direction": "FORWARD", "widthMeters": 1.0, "speedLimitKph": 10, "enabled": True}},
        {"id": "d1", "featureType": "DOCK",
         "geometry": {"type": "Point", "coordinates": [5, 1, 0]},
         "properties": {"dockType": "CHARGING", "headingDeg": 0, "clearanceMeters": 1.0, "isLocalizationAnchor": True}},
        {"id": "w1", "featureType": "WAYPOINT",
         "geometry": {"type": "Point", "coordinates": [5, 0.5, 0]},
         "properties": {"taskType": "PATROL_POINT", "label": "p1", "headingDeg": 0}},
    ])
    resp = run_validation(snap, META)
    assert resp.issues == []
    assert resp.summary.blocking_count == 0
