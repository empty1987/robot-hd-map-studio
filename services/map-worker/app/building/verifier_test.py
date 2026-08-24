"""verifier 单测:LL2-4xx + ADR 反证(T5)。"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels
from app.building.osm_writer import write_osm
from app.building.verifier import verify_osm


def _channel(fid, coords, direction="FORWARD"):
    return ParsedFeature(id=fid, feature_type="CHANNEL", geometry_type="LineString",
                        coordinates=coords, properties={"direction": direction})


def test_ll2_401_合法osm无issue():
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]]),
                              _channel("ch-B", [[10,0,0],[20,0,0]])])
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert not any(i.code == "LL2-401" for i in issues)


def test_ll2_401_损坏xml有issue():
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]])])
    issues = verify_osm(result, "<osm><not-closed>")
    assert any(i.code == "LL2-401" for i in issues)


def test_ll2_402_缝合后连通无issue():
    # A 尾与 B 首端点一致 → 缝合共享 node → 路由图应连通
    result = stitch_channels([_channel("ch-A", [[0,0,0],[10,0,0]]),
                              _channel("ch-B", [[10,0,0],[20,0,0]])])
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert not any(i.code == "LL2-402" for i in issues), \
        "端点缝合的通道在路由图中应连通"


def test_t5反证_关缝合ll2_402失败():
    # 反证:tolerance=0.0 关缝合 → A 尾/B 首独立 node → 路由图断开 → LL2-402 触发
    a = _channel("ch-A", [[0,0,0],[10,0,0]])
    b = _channel("ch-B", [[10,0,0],[20,0,0]])
    result = stitch_channels([a, b], tolerance=0.0)
    xml = write_osm(result)
    issues = verify_osm(result, xml)
    assert any(i.code == "LL2-402" for i in issues), \
        "关缝合时路由图连通性断言必须失败(ADR 反证)"
