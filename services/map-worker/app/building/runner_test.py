"""runner + /internal/build 端点集成测试。

runner 串联 parse→stitch→write→verify→upload,本测试聚焦编排分支:
- 成功分支(真实 verify_osm 返回空)→ 上传 + sha256
- 失败分支(真实 verify_osm 返回 LL2-403/404)→ 早退,不上传

Task 7 移除了 Task 6 的 verify_osm monkeypatch。触发条件(LL2-403 因 osm_writer
缺 regulatory_element 恒触发)已由 Task 7 在 osm_writer 追加最小 regulatory_element
relation 消除:有 lanelet 时 osm_xml 含 type="regulatory_element",LL2-403 不再触发。
成功分支改用真实 verify_osm(连通夹具→缝合→issues 空→上传)。

失败分支裁决:run_build 用默认容差(ENDPOINT_TOLERANCE_M=0.5),真实 LL2-402
要求"端点空间一致但不缝合"(需 tolerance=0),默认容差下缝合必共享 node,无法
用合法非空几何真实触发 LL2-402。故失败分支改用空 features(无 CHANNEL)夹具:
osm_writer 无 lanelet 时不生成 regulatory_element → 真实 LL2-403 触发(空地图缺
Autoware 强制元素),等价测试"issues 非空→早退不上传"编排逻辑。LL2-402 的判定
本身由 verifier_test.py T5 反证覆盖(直接调 stitch_channels(tolerance=0.0))。

upload_osm 的 MinIO stub 保留(runner 测试不依赖真实 MinIO,I/O 隔离)。
"""
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from fastapi.testclient import TestClient

from app.main import app
from app.building import runner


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


def _snapshot_empty():
    """空地图(无 CHANNEL)。osm_writer 无 lanelet → 不生成 regulatory_element → 真实 LL2-403。"""
    return {
        "features": [],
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
    # 真实 verify_osm:连通夹具→缝合共享 node→LL2-402 无;osm_writer 已补
    # regulatory_element→LL2-403 无;turn_direction 已在 osm_writer→LL2-404 无。
    # issues==[]→上传成功。
    # 避免真实 MinIO:stub upload_osm(签名 upload_osm(osm_xml, snapshot_id, validation_run_id, client=None))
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


def test_build_空地图LL2_403失败不产出(monkeypatch):
    # 真实 verify_osm:空 features→无 lanelet→osm_writer 不生成 regulatory_element
    # → LL2-403 触发(空地图缺 Autoware 强制元素)→ issues 非空→早退不上传。
    # 双保险:若 run_build 误调 upload_osm,立即抛错(预期不会触发,因 issues 非空早退)
    monkeypatch.setattr(runner, "upload_osm",
                        lambda *a, **k: (_ for _ in ()).throw(AssertionError("不应上传")))
    payload = _payload(_snapshot_empty())
    client = TestClient(app)
    resp = client.post("/internal/build", json=payload)
    assert resp.status_code == 200
    body = resp.json()
    assert body["osmObjectKey"] is None
    assert body["lanelet2Sha256"] is None
    assert any(i["code"] == "LL2-403" for i in body["issues"])
