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
    # 干净的 CHANNEL,无问题
    snap = _snap(features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
        "properties": {},
    }])
    resp = run_validation(snap, META)
    assert resp.issues == []
    assert resp.summary.blocking_count == 0


def test_input_001_propagates():
    # sha256 缺失 → INPUT-001 BLOCKING,汇总正确
    snap = _snap(sha256="")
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
    snap = _snap(sha256="", features=[{
        "id": "f1", "featureType": "CHANNEL",
        "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [0.5, 0, 0]]},
        "properties": {},
    }])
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
