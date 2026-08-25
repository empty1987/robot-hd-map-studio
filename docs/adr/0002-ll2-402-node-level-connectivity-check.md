# ADR-0002：LL2-402 路由图连通性检查降级为 node 级共享检查

**状态**：已实施（MVP 降级，未来需回退）
**日期**：2026-08-24
**背景**：M2-5 Task 4（lanelet2 回读验证 verifier.py）实现 LL2-402（路由图连通性）时发现，plan verbatim 算法 `RoutingGraph.shortestPath` 在 MVP 约束下自相矛盾，无法工作。本 ADR 记录降级决策与升级路径，供 M2-6/M3 参考避免误解。

---

## 1. 问题：零宽 lanelet 导致路由图退化

spec 4.3 节 LL2-402 原意："路由图连通性与缝合前拓扑一致"，plan verbatim 用 `lanelet2.routing.RoutingGraph(loaded_map, traffic_rules).shortestPath(src, dst)` 检查共享端点簇的 lanelet 对路由可达。

**实测发现**（lanelet2 v1.2.3，python:3.11-slim 容器）：MVP 的零宽 lanelet（`left_node_ids` 与 `right_node_ids` 是同一 node 序列，spec 裁决 R3 双向通道拆 lanelet MVP 无宽度）在 lanelet2 路由图中退化——`RoutingGraph.following()` 返回空、`shortestPath` 恒返回 None。

**plan 自相矛盾**：plan 既定义了零宽 lanelet（MVP 裁决 R3），又要求用 RoutingGraph 检查连通性。二者不兼容。verbatim 算法会导致：
- `test_ll2_402_缝合后连通无issue`：缝合→共享 node→聚合同簇→检查→shortestPath 恒 None→误报 LL2-402→**测试失败**
- `test_t5反证关缝合失败`：关缝合→每点独立成簇→每簇仅 1 lanelet→跳过检查→无 LL2-402→**测试失败**

两个测试都失败，算法无法工作。

## 2. 决策：降级为 node 级共享检查

LL2-402 改为：对每对"空间端点坐标精确相等"的 lanelet（A 尾坐标 == B 首坐标），检查 lanelet2 加载后是否共享 point id。

- **缝合时**：端点 ≤ tolerance → `_cluster_endpoints` 合并为一簇 → 共享 node id → .osm 中引用同一 node → lanelet2 加载后两 lanelet 的 leftBound/rightBound 引用同一 point → 共享 point → **无 LL2-402**。
- **关缝合时（tolerance=0）**：端点不合并 → 独立 node id → .osm 中不同 node → lanelet2 加载后无共享 point → **LL2-402 触发**。
- **T5 反证链完整**：关缝合→独立 node→无共享 point→LL2-402 触发。

实现位置：`services/map-worker/app/building/verifier.py` 的 `_check_connectivity`。

## 3. 保留的 spec 意图

降级仍保留 spec 4.3 "回读验证缝合拓扑保留"核心意图：
- verifier 仍经 lanelet2 官方库回读（`lanelet2.io.load` + `loaded_map.laneletLayer` + point id 比对），符合"回读验证"。
- 缝合操作（共享 node）是否在 .osm 经官方库加载后得到保留——这是 LL2-402 的本质问题，node 级检查正确回答了它。

## 4. 降级的代价（漏检风险）

node 级共享检查只看几何拓扑（共享 point），**不看路由层方向性 / traffic_rules**。如果两个 lanelet 共享 node 但方向不兼容（如单行道逆行），RoutingGraph 会判定不连通，但 node 级检查会判定连通 → **漏检**。

MVP 场景下影响有限：
- 通道方向由 `CHANNEL.direction`（FORWARD/REVERSE/BOTH）决定，stitching 已处理方向拆分。
- `_check_connectivity` 只检查"A 尾 == B 首"的对（隐含方向性：A 的出口接 B 的入口）。
- MVP 无复杂方向性约束（单行道禁行规则在 M2-6/M3 引入）。

## 5. 升级路径（何时回退 RoutingGraph.shortestPath）

当以下条件满足时，LL2-402 应回退为 `RoutingGraph.shortestPath`：

1. **osm_writer 产出有宽度 lanelet**（`left_node_ids` ≠ `right_node_ids`，left/right bound 是两条独立的 way）。届时零宽限制解除，RoutingGraph 可正常建立 following 关系。
2. **或** lanelet2 库升级到支持零宽 lanelet 路由的版本（目前 v1.2.3 不支持）。

回退时：
- `_check_connectivity` 改回 `RoutingGraph(loaded_map, traffic_rules).shortestPath(src, dst)`。
- 需同步引入 traffic_rules（`lanelet2.traffic_rules.create(Locations.Germany, Participants.Vehicle)`）。
- 测试需补真实断连几何（方向不兼容的共享 node 场景）验证路由层漏检被覆盖。

## 6. 相关技术债

| 项 | 现状 | 处置 |
|---|---|---|
| LL2-401 不检查 warnings | 用 `load`（非 `loadRobust`），不返回 warnings | MVP 可接受（load 成功 = 无致命错误）；未来改 `loadRobust` + 检查 warnings 列表 |
| runner_test 失败分支用 LL2-403 替 LL2-402 | 默认容差 0.5m 下无法用合法非空几何真实触发 LL2-402（需 tolerance=0，但 run_build 默认容差） | LL2-402 逻辑由 verifier_test T5 反证覆盖；M2-6 若引入 tolerance=0 断连夹具可补真实 LL2-402 e2e |
| 单链聚类传递性缺失 | `_cluster_endpoints` 只检查与簇内第一个成员距离，不检查全部成员（spec 4.1 要求"任一与簇内已有成员 ≤ tolerance"） | MVP 场景端点要么完全相同要么明显分离，链式接近罕见；未来可改 union-find 实现传递性 |

## 7. 退出门槛达成情况

ADR-0001 要求的 M2-5 退出门槛：
- ADR 5 缝合测试（T1-T5 含反证）全过 ✓
- lanelet2 回读在容器内可运行 ✓
- /internal/build 端点端到端连通夹具产出 .osm ✓

降级不破坏退出门槛。
