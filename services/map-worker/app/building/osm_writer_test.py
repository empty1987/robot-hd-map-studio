"""osm_writer 单测:生成的 XML 结构合规可解析。"""
import os, sys
import xml.etree.ElementTree as ET
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels
from app.building.osm_writer import write_osm


def _channel(fid, coords, direction="FORWARD"):
    return ParsedFeature(id=fid, feature_type="CHANNEL", geometry_type="LineString",
                        coordinates=coords, properties={"direction": direction})


def test_osm可解析且含节点标签():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]])])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    assert root.tag == "osm"
    assert root.get("version") == "0.6"
    for node in root.findall("node"):
        assert node.get("lat") is not None
        assert node.get("lon") is not None
        tags = {t.get("k"): t.get("v") for t in node.findall("tag")}
        assert "local_x" in tags
        assert "local_y" in tags
        assert "ele" in tags


def test_lanelet含左右bound_member():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]])])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    relations = root.findall("relation")
    assert len(relations) >= 1
    rel = relations[0]
    tags = {t.get("k"): t.get("v") for t in rel.findall("tag")}
    assert tags.get("type") == "lanelet"
    roles = {m.get("role") for m in rel.findall("member")}
    assert "left" in roles
    assert "right" in roles


def test_both方向生成两lanelet互指adjacent():
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]], direction="BOTH")])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    # 仅取 lanelet relation(regulatory_element 是地图级 relation,非 lanelet)
    lanelet_rels = [r for r in root.findall("relation")
                    if {t.get("k"): t.get("v") for t in r.findall("tag")}.get("type") == "lanelet"]
    assert len(lanelet_rels) == 2
    for rel in lanelet_rels:
        tags = {t.get("k"): t.get("v") for t in rel.findall("tag")}
        assert "adjacentLeft" in tags or "adjacentRight" in tags


def test_regulatory_element存在():
    """R-SCAN-2:有 lanelet 时 osm_writer 追加最小 regulatory_element(满足 LL2-403)。"""
    result = stitch_channels([_channel("ch-A", [[0, 0, 0], [10, 0, 0]])])
    xml = write_osm(result)
    root = ET.fromstring(xml)
    reg_rels = [r for r in root.findall("relation")
                if {t.get("k"): t.get("v") for t in r.findall("tag")}.get("type") == "regulatory_element"]
    assert len(reg_rels) == 1
    tags = {t.get("k"): t.get("v") for t in reg_rels[0].findall("tag")}
    assert tags.get("subtype") == "traffic_light"
