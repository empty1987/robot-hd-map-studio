"""runner + /internal/build 端点集成测试。

runner 串联 parse→stitch→write→verify→upload,本测试聚焦编排分支:
- 成功分支(verify_osm 返回空)→ 上传 + sha256
- 失败分支(verify_osm 返回 LL2-402)→ 早退,不上传

verify_osm 的真实 LL2-4xx 判定由 verifier_test.py 覆盖;本测试 monkeypatch
verify_osm 以隔离编排逻辑。原因:verify_osm 真实实现中 LL2-403(regulatory_element
缺失)依赖 Task 7 夹具层,尚未实现,真实调用恒产出 LL2-403,无法测试成功分支;
且 Task 6 约束禁止改 verifier/osm_writer、禁止实现 Task 7。
"""
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from fastapi.testclient import TestClient

from app.main import app
from app.building import runner
from app.models import ValidationIssueModel, IssueAnchor


def _ll2_402_issue() -> ValidationIssueModel:
    """构造一个 LL2-402 issue(模拟 verify_osm 失败产出)。"""
    return ValidationIssueModel(
        code="LL2-402", severity="BLOCKING",
        message="缝合端点空间一致但加载后未共享 node",
        feature_id=None, anchor=IssueAnchor(x=0.0, y=0.0, z=0.0))


def _snapshot_two_connected_channels():
    """两条首尾相接的通道(A 尾 [10,0,0] == B 首 [10,0,0])。

    feature 几何用 GeoJSON 嵌套结构 geometry:{type,coordinates}(parse_features
    读取 f["geometry"]["type"]/["coordinates"],非扁平 geometryType)。
    """
    return {
        "features": [
            {"id": "ch-A", "featureType": "CHANNEL",
             "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
             "properties": {"direction": "FORWARD"}},
            {"id": "ch-B", "featureType": "CHANNEL",
             "geometry": {"type": "LineString", "coordinates": [[10, 0, 0], [20, 0, 0]]},
             "properties": {"direction": "FORWARD"}},
        ],
        "source": {"assetId": "a1", "sha256": "x", "srid": 32650,
                   "origin": {"x": 0, "y": 0, "z": 0}},
    }


def _payload(snapshot):
    """构造 BuildRequest payload。snapshotContent 必须是 JSON 字符串(修正 1)。"""
    return {
        "snapshotId": "snap-1",
        "snapshotContent": json.dumps(snapshot),
        "pointCloudMeta": {"srid": 32650, "origin": {"x": 0, "y": 0, "z": 0},
                           "sha256": "x", "boundingBox": {"minX": 0, "minY": 0, "minZ": 0,
                           "maxX": 20, "maxY": 0, "maxZ": 0}},
        "validationRunId": "run-1",
    }


def test_build_连通通道返回osmObjectKey和sha256(monkeypatch):
    # 隔离编排成功分支:verify_osm 返回空(真实 LL2-403 依赖 Task 7,未实现)
    monkeypatch.setattr(runner, "verify_osm", lambda result, xml: [])
    # 避免真实 MinIO:stub upload_osm(签名匹配 upload_osm(osm_xml, snapshot_id, validation_run_id, client=None))
    # rid=validation_run_id=run-1,sid=snapshot_id=snap-1 → s3://lanelet2/run-1/snap-1.osm
    monkeypatch.setattr(runner, "upload_osm",
                        lambda xml, sid, rid, client=None: f"s3://lanelet2/{rid}/{sid}.osm")
    payload = _payload(_snapshot_two_connected_channels())
    client = TestClient(app)
    resp = client.post("/internal/build", json=payload, headers={"x-trace-id": "t1"})
    assert resp.status_code == 200
    body = resp.json()
    assert body["osmObjectKey"] == "s3://lanelet2/run-1/snap-1.osm"
    assert body["lanelet2Sha256"] is not None
    assert len(body["lanelet2Sha256"]) == 64
    assert body["issues"] == []


def test_build_断连通道LL2_402失败不产出(monkeypatch):
    # 失败分支:verify_osm 返回 LL2-402 → run_build 在 if issues: 早退,不上传
    monkeypatch.setattr(runner, "verify_osm",
                        lambda result, xml: [_ll2_402_issue()])
    # 双保险:若 run_build 误调 upload_osm,立即抛错(预期不会触发,因 issues 非空早退)
    monkeypatch.setattr(runner, "upload_osm",
                        lambda *a, **k: (_ for _ in ()).throw(AssertionError("不应上传")))
    payload = _payload(_snapshot_two_connected_channels())
    client = TestClient(app)
    resp = client.post("/internal/build", json=payload)
    assert resp.status_code == 200
    body = resp.json()
    assert body["osmObjectKey"] is None
    assert body["lanelet2Sha256"] is None
    assert any(i["code"] == "LL2-402" for i in body["issues"])
