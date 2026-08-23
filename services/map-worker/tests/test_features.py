"""features.py 解析测试。"""
import pytest

from app.features import parse_features, parse_source


def test_parse_empty_features(empty_snapshot):
    assert parse_features(empty_snapshot) == []


def test_parse_waypoint(waypoint_snapshot):
    feats = parse_features(waypoint_snapshot)
    assert len(feats) == 1
    f = feats[0]
    assert f.id == "33333333-3333-3333-3333-333333333333"
    assert f.feature_type == "WAYPOINT"
    assert f.geometry_type == "Point"
    assert f.coordinates == [[1.0, 2.0, 0.0]]
    assert f.properties == {"taskType": "PATROL_POINT"}


def test_parse_channel_linestring(channel_snapshot):
    feats = parse_features(channel_snapshot)
    f = feats[0]
    assert f.geometry_type == "LineString"
    assert f.coordinates == [[0.0, 0.0, 0.0], [10.0, 0.0, 0.0]]


def test_parse_polygon():
    snap = '{"schemaVersion":"1.0","revisionId":"r","source":{"pointCloudAssetId":"a","pointCloudSha256":"s","srid":4547,"origin":{"x":0,"y":0,"z":0}},"features":[{"id":"z","featureType":"ZONE","geometry":{"type":"Polygon","coordinates":[[[0,0,0],[1,0,0],[1,1,0],[0,0,0]]]},"properties":{}}],"relations":[]}'
    feats = parse_features(snap)
    assert feats[0].geometry_type == "Polygon"
    assert feats[0].coordinates == [[[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 0, 0]]]


def test_parse_source(empty_snapshot):
    src = parse_source(empty_snapshot)
    assert src["pointCloudSha256"] == "abc123"
    assert src["srid"] == 4547
    assert src["origin"] == {"x": 0.0, "y": 0.0, "z": 0.0}


def test_parse_invalid_json_raises():
    with pytest.raises(ValueError):
        parse_features("not json")
