"""stitching 单测:ADR-0001 点名缝合测试(含反证数据)。"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.features import ParsedFeature
from app.building.stitching import stitch_channels, StitchedNode, StitchedLanelet


def _channel(fid: str, coords: list, direction: str = "FORWARD") -> ParsedFeature:
    """构造 CHANNEL LineString 夹具。coordinates=[[x,y,z],...]。"""
    return ParsedFeature(
        id=fid, feature_type="CHANNEL", geometry_type="LineString",
        coordinates=coords, properties={"direction": direction},
    )


def test_t1_相同端点不同通道共享同一节点():
    # 两条通道,首尾端点坐标完全一致(不同 operationId/id)
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    # A 的尾点与 B 的首点坐标一致 → 应为同一 node_id
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail == b_head, "端点坐标一致的通道应缝合为同一 node"


def test_t2_端点距离超过容差为不同节点():
    from app.config import ENDPOINT_TOLERANCE_M
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    # B 首点距 A 尾点(10,0) 刚好超过容差
    gap = ENDPOINT_TOLERANCE_M + 0.01
    b = _channel("ch-B", [[10 + gap, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail != b_head, "端点距离超过容差应为不同 node"


def test_t3_三通道端点汇聚一点为一个节点():
    a = _channel("ch-A", [[0, 0, 0], [5, 5, 0]])
    b = _channel("ch-B", [[10, 0, 0], [5, 5, 0]])
    c = _channel("ch-C", [[5, 10, 0], [5, 5, 0]])
    result = stitch_channels([a, b, c])
    # 三条通道的汇聚端点(5,5)应为同一 node
    ends = [
        result.lanelets[0].left_node_ids[-1],
        result.lanelets[1].left_node_ids[-1],
        result.lanelets[2].left_node_ids[-1],
    ]
    assert len(set(ends)) == 1, "三通道汇聚点应为单一 node"


def test_t4_缝合节点坐标取簇内均值():
    # A 尾点 (10,0,0)、B 首点 (10,0.3,0),距离 0.3 ≤ 0.5 容差 → 同簇
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0.3, 0], [20, 0, 0]])
    result = stitch_channels([a, b])
    a_tail_id = result.lanelets[0].left_node_ids[-1]
    node = next(n for n in result.nodes if n.node_id == a_tail_id)
    # 簇内均值:X=(10+10)/2=10, Y=(0+0.3)/2=0.15, Z=0
    assert node.local_x == 10.0
    assert abs(node.local_y - 0.15) < 1e-9
    assert node.ele == 0.0


def test_t5反证_关缝合端点不共享():
    # 反证:tolerance=0.0 等价关闭缝合 → 端点各自独立 node
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]])
    b = _channel("ch-B", [[10, 0, 0], [20, 0, 0]])
    result = stitch_channels([a, b], tolerance=0.0)
    a_tail = result.lanelets[0].left_node_ids[-1]
    b_head = result.lanelets[1].left_node_ids[0]
    assert a_tail != b_head, "关缝合(tolerance=0)时端点不应共享"
    # 该反证数据在 Task 4 verifier 的 LL2-402 反证测试中复用


def test_both方向生成两个反向配对lanelet():
    a = _channel("ch-A", [[0, 0, 0], [10, 0, 0]], direction="BOTH")
    result = stitch_channels([a])
    assert len(result.lanelets) == 2
    fwd, rev = result.lanelets
    assert fwd.paired_lanelet_id == rev.lanelet_id
    assert rev.paired_lanelet_id == fwd.lanelet_id
