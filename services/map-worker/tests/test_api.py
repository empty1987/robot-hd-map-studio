"""FastAPI TestClient 端到端:/health 与 /internal/validate。"""
import json

from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def test_health():
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "UP"}


def test_validate_clean():
    snap = json.dumps({
        "schemaVersion": "1.0", "revisionId": "r",
        "source": {"pointCloudAssetId": "a", "pointCloudSha256": "abc",
                    "srid": 4547, "origin": {"x": 0, "y": 0, "z": 0}},
        "features": [{
            "id": "f1", "featureType": "CHANNEL",
            "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
            "properties": {},
        }], "relations": [],
    }, sort_keys=True)
    body = {"snapshotId": "s", "snapshotContent": snap,
            "pointCloudMeta": {"srid": 4547, "origin": {"x": 0, "y": 0, "z": 0},
                               "sha256": "abc",
                               "boundingBox": {"minX": -100, "minY": -100, "minZ": 0,
                                               "maxX": 100, "maxY": 100, "maxZ": 50}}}
    r = client.post("/internal/validate", json=body)
    assert r.status_code == 200
    data = r.json()
    assert data["issues"] == []
    assert data["summary"]["blockingCount"] == 0


def test_validate_bad_snapshot_returns_400():
    body = {"snapshotId": "s", "snapshotContent": "not json",
            "pointCloudMeta": {"srid": 4547, "origin": {"x": 0, "y": 0, "z": 0},
                               "sha256": "abc",
                               "boundingBox": {"minX": 0, "minY": 0, "minZ": 0,
                                               "maxX": 1, "maxY": 1, "maxZ": 1}}}
    r = client.post("/internal/validate", json=body)
    assert r.status_code == 400
