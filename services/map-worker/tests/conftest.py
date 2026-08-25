"""共享 fixture:构造自洽快照 JSON 供规则测试复用。"""
import json

import pytest


def make_snapshot(features=None, origin=None, sha256="abc123", srid=4547, asset_id="22222222-2222-2222-2222-222222222222"):
    """构造与 SnapshotSerializer 输出形状一致的快照 JSON 字符串。

    根对象键字典序(与序列化器一致):
      {features, revisionId, schemaVersion, source}
    source: {pointCloudAssetId, pointCloudSha256, srid, origin:{x,y,z}}
    """
    origin = origin or {"x": 0.0, "y": 0.0, "z": 0.0}
    snap = {
        "schemaVersion": "1.0",
        "revisionId": "11111111-1111-1111-1111-111111111111",
        "source": {
            "pointCloudAssetId": asset_id,
            "pointCloudSha256": sha256,
            "srid": srid,
            "origin": origin,
        },
        "features": features or [],
        "relations": [],
    }
    return json.dumps(snap, sort_keys=True)


@pytest.fixture
def empty_snapshot():
    return make_snapshot()


@pytest.fixture
def waypoint_snapshot():
    return make_snapshot(features=[
        {
            "id": "33333333-3333-3333-3333-333333333333",
            "featureType": "WAYPOINT",
            "geometry": {"type": "Point", "coordinates": [1.0, 2.0, 0.0]},
            "properties": {"taskType": "PATROL_POINT"},
        }
    ])


@pytest.fixture
def channel_snapshot():
    return make_snapshot(features=[
        {
            "id": "33333333-3333-3333-3333-333333333333",
            "featureType": "CHANNEL",
            "geometry": {"type": "LineString", "coordinates": [[0.0, 0.0, 0.0], [10.0, 0.0, 0.0]]},
            "properties": {"direction": "FORWARD", "speedLimitKph": 5, "width": 2.0},
        }
    ])
