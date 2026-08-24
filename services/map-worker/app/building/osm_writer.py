"""手写 .osm XML(不依赖 lanelet2 库,spec 裁决 R2)。

lanelet2 .osm 约定:node/way/relation 均为整数 id。lanelet 的 left/right bound
是 <way>,通过 <relation type="lanelet"> 的 <member role="left"/"right"> 引用。
lat/lon 属性必须存在(防解析器崩);local_x/local_y/ele 作为 node 标签(Autoware 用)。

ID 分段(三段不重叠,继承 stitching):
  - node id:1 起(stitching 产出)
  - way id:1001 起(本模块从 1001 递增,每 lanelet 消耗 2 个 way)
  - relation id:复用 stitching 的 lanelet_id(5001 起),避免与 node/way 段重叠
"""
import xml.etree.ElementTree as ET

from app.building.stitching import StitchResult, StitchedLanelet


def write_osm(result: StitchResult) -> str:
    """生成 .osm XML 字符串。"""
    osm = ET.Element("osm", {"version": "0.6", "generator": "hd-map-studio-map-worker"})
    # node
    for n in result.nodes:
        node = ET.SubElement(osm, "node", {
            "id": str(n.node_id),
            "lat": f"{n.lat:.9f}", "lon": f"{n.lon:.9f}",
        })
        ET.SubElement(node, "tag", {"k": "local_x", "v": f"{n.local_x:.6f}"})
        ET.SubElement(node, "tag", {"k": "local_y", "v": f"{n.local_y:.6f}"})
        ET.SubElement(node, "tag", {"k": "ele", "v": f"{n.ele:.6f}"})
    # way(left/right bound,MVP 中 left=right 同 node 序列)
    way_id = 1001
    # lanelet_id → (left_way_id, right_way_id)
    way_map: dict[int, tuple[int, int]] = {}
    for ll in result.lanelets:
        left_wid = way_id; right_wid = way_id + 1
        way_map[ll.lanelet_id] = (left_wid, right_wid)
        for wid, nids in ((left_wid, ll.left_node_ids), (right_wid, ll.right_node_ids)):
            way = ET.SubElement(osm, "way", {"id": str(wid)})
            for nid in nids:
                ET.SubElement(way, "nd", {"ref": str(nid)})
        way_id += 2
    # relation(id 复用 stitching lanelet_id,5001 起,与 node/way 段不重叠)
    for ll in result.lanelets:
        left_wid, right_wid = way_map[ll.lanelet_id]
        rel = ET.SubElement(osm, "relation", {"id": str(ll.lanelet_id)})
        ET.SubElement(rel, "member", {"type": "way", "ref": str(left_wid), "role": "left"})
        ET.SubElement(rel, "member", {"type": "way", "ref": str(right_wid), "role": "right"})
        ET.SubElement(rel, "tag", {"k": "type", "v": "lanelet"})
        # R-SCAN-2:必加 turn_direction(满足 LL2-404 静态检查)
        ET.SubElement(rel, "tag", {"k": "turn_direction", "v": "straight"})
        if ll.paired_lanelet_id is not None:
            # BOTH 方向互指(spec 裁决 R3):两 lanelet 互指对方
            ET.SubElement(rel, "tag", {"k": "adjacentLeft", "v": str(ll.paired_lanelet_id)})
    ET.indent(osm)
    return ET.tostring(osm, encoding="unicode")
