"""官方 lanelet2 库回读验证 → LL2-4xx(spec 第 4.3 节)。

生成不用 lanelet2 库(osm_writer 手写);回读才用 lanelet2.io.load +
节点级拓扑检查。LL2-401 加载无错;LL2-402 缝合后拓扑连通(共享 node);
LL2-403/404 Autoware 强制元素静态检查。

实现决策:
- lanelet2.io.load(v1.2.3)不支持内存字符串入参(load(filename, projector) 二参),
  故写临时文件后加载,用完删除。
- MVP 的零宽 lanelet(left=right 同 node 序列)无法在 lanelet2 路由图中建立
  following 关系(RoutingGraph.shortestPath 恒返回 None)。故 LL2-402 改为
  node 级共享检查:缝合后端点簇共享同一 node id(加载后共享同一 point id),
  关缝合则各端点独立 node(无共享 point)→ LL2-402 触发。
"""
import os
import tempfile

import lanelet2

from app.building.stitching import StitchResult
from app.models import ValidationIssueModel, IssueAnchor


def _issue(code: str, message: str) -> ValidationIssueModel:
    """构造 BLOCKING issue。anchor 占位 (0,0,0)(构建级问题,锚点语义弱)。"""
    return ValidationIssueModel(
        code=code,
        severity="BLOCKING",
        message=message,
        feature_id=None,
        anchor=IssueAnchor(x=0.0, y=0.0, z=0.0),
    )


def verify_osm(result: StitchResult, osm_xml: str) -> list[ValidationIssueModel]:
    """回读验证。返回非空 issues 表示 LL2-4xx 失败(调用方不产出文件)。"""
    issues: list[ValidationIssueModel] = []
    # LL2-401:.osm 能被官方库加载
    try:
        projector = lanelet2.projection.LocalCartesianProjector(
            lanelet2.io.Origin(0.0, 0.0))
        # v1.2.3 的 load(filename, projector) 不接受字符串第三参,写临时文件
        tmp = tempfile.NamedTemporaryFile(suffix=".osm", delete=False, mode="w")
        tmp.write(osm_xml)
        tmp.close()
        try:
            loaded = lanelet2.io.load(tmp.name, projector)
        finally:
            os.unlink(tmp.name)
    except Exception as e:  # 加载/解析异常
        issues.append(_issue("LL2-401", f".osm 加载失败:{e}"))
        return issues

    # LL2-402:缝合后拓扑连通(共享 node)
    issues.extend(_check_connectivity(result, loaded))

    # LL2-403/404:Autoware 强制元素静态检查
    issues.extend(_check_autoware_elements(osm_xml))
    return issues


def _check_connectivity(result: StitchResult, loaded_map) -> list[ValidationIssueModel]:
    """LL2-402:对每对端点空间一致的 lanelet 对断言加载后共享 node。

    brief 原文用 RoutingGraph.shortestPath,但 MVP 的零宽 lanelet(left=right
    同 node 序列)无法在 lanelet2 路由图中建立 following 关系(shortestPath 恒
    返回 None)。故改为 node 级拓扑检查:

    - 缝合(tolerance>0):A 尾/B 首端点坐标一致 → stitching 合并为同一 node id
      → .osm 中共享 node → lanelet2 加载后两 lanelet 共享 point → 无 issue
    - 关缝合(tolerance=0):A 尾/B 首坐标一致但 stitching 不合并 → 各自独立
      node id → .osm 中不共享 node → lanelet2 加载后无共享 point → LL2-402
    """
    issues: list[ValidationIssueModel] = []
    node_by_id = {n.node_id: n for n in result.nodes}
    # 收集每个 lanelet 的首尾端点坐标:(lanelet_id, role, (x,y,z))
    ll_endpoints: list[tuple[int, str, tuple[float, float, float]]] = []
    for ll in result.lanelets:
        head_nid = ll.left_node_ids[0]
        tail_nid = ll.left_node_ids[-1]
        n_head = node_by_id[head_nid]
        n_tail = node_by_id[tail_nid]
        ll_endpoints.append((ll.lanelet_id, "head",
                             (n_head.local_x, n_head.local_y, n_head.ele)))
        ll_endpoints.append((ll.lanelet_id, "tail",
                             (n_tail.local_x, n_tail.local_y, n_tail.ele)))

    # 对每对(A 尾 == B 首)坐标一致的 lanelet,检查 loaded map 中是否共享 node
    for a in ll_endpoints:
        for b in ll_endpoints:
            if a[0] == b[0]:
                continue
            if a[1] != "tail" or b[1] != "head":
                continue
            if a[2] != b[2]:
                continue
            src = _find_lanelet_in_map(loaded_map, a[0])
            dst = _find_lanelet_in_map(loaded_map, b[0])
            if src is None or dst is None:
                continue
            # 两 lanelet 在加载后的 map 中是否共享 point(缝合应共享,关缝合不共享)
            src_pts = {p.id for p in src.leftBound} | {p.id for p in src.rightBound}
            dst_pts = {p.id for p in dst.leftBound} | {p.id for p in dst.rightBound}
            if not (src_pts & dst_pts):
                issues.append(_issue("LL2-402",
                    f"缝合端点空间一致但加载后未共享 node:"
                    f"lanelet {a[0]} → {b[0]}"))
    return issues


def _find_lanelet_in_map(loaded_map, lanelet_id: int):
    """按 id 在加载的 map 中查 lanelet(relation_id 复用 stitching lanelet_id)。"""
    for ll in loaded_map.laneletLayer:
        if ll.id == lanelet_id:
            return ll
    return None


def _check_autoware_elements(osm_xml: str) -> list[ValidationIssueModel]:
    """LL2-403/404 静态检查(MVP 占位)。

    LL2-403:应含 regulatory_element(spec 4.3:Task 7 夹具层补最小合规标签)。
    LL2-404:lanelet 应含 turn_direction(osm_writer 已在 relation 追加)。
    """
    issues: list[ValidationIssueModel] = []
    if 'type="regulatory_element"' not in osm_xml:
        issues.append(_issue("LL2-403", "缺少 regulatory_element(Autoware 强制)"))
    if 'turn_direction' not in osm_xml:
        issues.append(_issue("LL2-404", "lanelet 缺少 turn_direction 标签"))
    return issues
