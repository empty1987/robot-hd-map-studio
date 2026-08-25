"""TOPO-2xx 规则测试(规格第 164-173 行)。"""
from app.features import ParsedFeature
from app.validation.rules_topology import run_topology_rules
from app.validation.result import Severity


def _channel(fid, coords):
    return ParsedFeature(fid, "CHANNEL", "LineString", coords, {})


def _waypoint(fid, coord):
    return ParsedFeature(fid, "WAYPOINT", "Point", [coord], {})


def _dock(fid, coord, anchor=False):
    props = {"isLocalizationAnchor": anchor}
    return ParsedFeature(fid, "DOCK", "Point", [coord], props)


def test_topo_201_connected_endpoints_no_issue():
    # 两条通道的四个端点两两在容差(0.5m)内,应相连,无问题
    # c2 平行于 c1,首尾两端各自靠近 c1 对应端点
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[0.1, 0.1, 0], [5.1, 0.1, 0]])  # c1/c2 首点距 0.14m,末点距 0.14m,均 < 0.5m
    assert not any(i.code == "TOPO-201" for i in run_topology_rules([a, b]))


def test_topo_201_isolated_endpoint_reported():
    # 两条通道端点相距很远,c1 末点孤立
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[100, 100, 0], [110, 100, 0]])
    issues = run_topology_rules([a, b])
    topo201 = [i for i in issues if i.code == "TOPO-201"]
    assert len(topo201) >= 1
    assert all(i.severity == Severity.BLOCKING for i in topo201)
    assert all(i.feature_id is not None for i in topo201)  # 带所属通道 featureId


def test_topo_201_anchor_is_endpoint_midpoint():
    # 孤立端点锚点取该端点与最近其他端点的中点(近似)
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])  # 末点 (5,0,0)
    b = _channel("c2", [[100, 0, 0], [110, 0, 0]])  # 首点 (100,0,0),距 c1 末点 95m
    issues = run_topology_rules([a, b])
    topo201 = [i for i in issues if i.code == "TOPO-201"]
    assert len(topo201) >= 1
    # c1 末点 (5,0,0) 与 c2 首点 (100,0,0) 中点 = (52.5, 0, 0)
    assert any(abs(i.anchor[0] - 52.5) < 0.01 for i in topo201)


def test_topo_202_isolated_channel_reported():
    # 两条相距很远的通道,互不相连 → 各自孤立,TOPO-202(孤立通道)
    # 注:单条通道构成规模为 1 的完整网络,不算孤立,故用两条断开通道验证
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[100, 0, 0], [110, 0, 0]])  # 距 c1 端点 95m,远超容差
    issues = run_topology_rules([a, b])
    assert any(i.code == "TOPO-202" and i.severity == Severity.BLOCKING for i in issues)


def test_topo_202_connected_channel_no_issue():
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[5, 0, 0], [10, 0, 0]])  # 端点重合
    assert not any(i.code == "TOPO-202" for i in run_topology_rules([a, b]))


def test_topo_201_202_single_channel_not_isolated():
    # 单条通道构成规模为 1 的完整网络,端点/通道均不判孤立(避免误报)
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    issues = run_topology_rules([a])
    assert not any(i.code == "TOPO-201" for i in issues)
    assert not any(i.code == "TOPO-202" for i in issues)


def test_topo_203_waypoint_near_channel_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    wp = _waypoint("w1", [5, 1, 0])  # 距通道 1m < 3m
    assert not any(i.code == "TOPO-203" for i in run_topology_rules([ch, wp]))


def test_topo_203_waypoint_far_from_channel_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    wp = _waypoint("w1", [5, 10, 0])  # 距通道 10m > 3m
    issues = run_topology_rules([ch, wp])
    topo203 = [i for i in issues if i.code == "TOPO-203"]
    assert len(topo203) == 1
    assert topo203[0].feature_id == "w1"
    assert topo203[0].anchor == (5, 10, 0)  # 锚点=任务点坐标


def test_topo_203_waypoint_no_channels_reported():
    wp = _waypoint("w1", [5, 5, 0])
    issues = run_topology_rules([wp])
    assert any(i.code == "TOPO-203" for i in issues)


def test_topo_204_dock_near_channel_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    dock = _dock("d1", [5, 2, 0])  # 距通道 2m < 3m
    assert not any(i.code == "TOPO-204" for i in run_topology_rules([ch, dock]))


def test_topo_204_dock_far_from_channel_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    dock = _dock("d1", [50, 50, 0])  # 距通道很远
    issues = run_topology_rules([ch, dock])
    assert any(i.code == "TOPO-204" and i.feature_id == "d1" for i in issues)
