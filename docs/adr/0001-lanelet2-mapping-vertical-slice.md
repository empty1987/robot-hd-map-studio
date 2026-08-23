# ADR-0001：语义对象 → Lanelet2 映射的纵向切片验证

**状态**：已验证（部分结论，非最终设计）
**日期**：2026-08-19
**背景**：M1 子阶段 B 即将设计 CHANNEL/ZONE 等对象的数据模型，而这些对象最终要变成 Lanelet2 `.osm` 供 Autoware 消费的映射规则从未被验证过。蓝图全文对这一步只有一句话（"Builder Worker 从冻结草稿生成 Lanelet2 `.osm`"），存在 M1 冻结一个未经验证能否落地的数据模型的风险。本 ADR 记录一次真实数据端到端纵向切片的实测结果，用于在 M1 数据模型定稿前修正契约。

**输入数据**：真实 LIO-SAM 输出点云 `GlobalMap.pcd`（binary，`x y z intensity`，1,743,896 点，27MB），非合成夹具。

---

## 1. 转换管线（asset-worker）：PDAL + PotreeConverter 2.0

### 验证方法
用 Docker 拉官方 `pdal/pdal` 镜像 + 从 GitHub 源码编译 PotreeConverter 2.0（`git clone` 官方仓库 + CMake Release 构建，非第三方镜像——第三方 Docker Hub 上的 PotreeConverter 镜像版本不可控，多数是不兼容的 v1.x），对真实文件执行 `m0-6-pointcloud-lod` 分支实际会跑的命令。

### 结果：通过，且发现一个此前被忽略的正向事实

| 步骤 | 命令 | 结果 |
|---|---|---|
| `pdal info --summary` | 直接读 binary PCD | 174 万点、`x,y,z,intensity` 四字段，零配置读取成功 |
| `pdal translate input.pcd output.las` | 分支 `pcdToLas.ts` 的确切命令 | 成功，点数零损失，intensity 保留为 LAS 原生 `Intensity` 字段（非扩展维度） |
| `PotreeConverter input.las -o octree -m random` | 分支 `convertToOctree.ts` 的确切命令 | 7 秒完成，产出 `metadata.json`/`octree.bin`/`hierarchy.bin`，八叉树深度 7 层（真实多级 LOD，非旧代码的单层 8 叶子硬编码） |

**关键发现**：`metadata.json` 的 `attributes` 数组里 `intensity` 作为一等属性被完整保留（`uint16`，`min:0 max:255`）。这意味着：

1. **现有 `services/asset-worker/src/pcdParser.ts` 对真实数据完全不可用**——它硬编码 `if (dataMode !== "ascii") throw`，且只提取 x/y/z。LIO-SAM 默认输出就是 binary PCD，这不是边缘情况，是唯一情况。M0-6 不是"优化项"，是"让真实数据能进系统的前提"。
2. **前端着色可以直接用 intensity**，不需要额外的强度估算或伪着色方案——这是 M0-6 范围应该纳入而非事后补的一项。

### 千万级规模压测（2026-08-20 补测，结果见 implementation-status.md M0-6 章节）
用 PDAL 官方公开测试数据集 Autzen Stadium LiDAR（`github.com/PDAL/data`，1065.3336 万点，LAS 1.2，53.7MB，公开可复现、无需账号）跑同一套转换镜像：**转换耗时 13.0 秒，内存峰值 2.7GB**，产物 `octree.bin` 355.6MB，八叉树深度 7 层，10 个属性（含 intensity/classification/rgb/gps-time）全部正确保留。管线正确性与耗时/内存量级在千万级下已证实。

### 仍待验证
- 浏览器端 `@pnext/three-loader` 流式加载在千万级下的实际渲染帧率——依赖真实 WebGL 上下文，自动化环境无法验证，需要人工在真实浏览器里打开验证。

---

## 2. Lanelet2 映射规则：核心风险已被实测证实

### 验证方法
手工构造一个 T 形路口测试地图（通道 A 双向、通道 B 单向，坐标取自真实点云边界框内 `X:-55~355, Y:-154~96`），用 PyPI 官方 `lanelet2` 包（`fzi-forschungszentrum-informatik` 官方项目发布的预编译 wheel，非第三方）加载并构建路由图。

### 结果 1：格式规则全部通过

- 每个 node 携带 `local_x`/`local_y`/`ele` 标签 + 占位 `lat='0' lon='0'`（首次实测发现：**这个占位值不能全填相同数值**，否则所有点在投影后重合到同一坐标，见下方"踩坑记录"）
- 顶层 `MetaInfo` 元素与 `node`/`way`/`relation` 同级
- 加载 `lanelet2.io.loadRobust()` **零警告**，格式完全合法

### 结果 2（本次切片最重要的发现）：连通性判定严格按 node id，不认坐标

构造了一组正例 + 反证对照：

| lanelet | 关系 | 结果 |
|---|---|---|
| A 正向 → B | B 的起点**显式复用** A 正向终点的 node id | 路由图判定 `following: A正向 → B` ✅ |
| A 反向 ↔ B | 边界点**坐标数值上跟 B 的边界点几乎重合**，但各自独立生成 node id（未手动复用） | **路由图未产生任何连通边** ❌ |

**结论（已证实，非推断）**：Lanelet2 的路由图邻接关系完全由"是否共享同一个 point/node id"决定，坐标碰巧相同没有任何意义。

### 对现有契约的直接冲击

`packages/contracts/openapi/studio-api.yaml` 里 `SemanticFeature.geometry` 是独立的 GeoJSON `LineString`/`Polygon`，**每个对象自己存一份坐标数组，跨对象没有共享点的概念**。工程师在编辑器里把两条通道画得"看起来接上了"，坐标数值一致，按今天的实测结果，Builder 如果只是简单地逐对象转换坐标，**生成的 lanelet 在 Autoware 眼里是断开的**——机器人不会把它们识别成一条连续可通行路径。

**这不是可以留到 M2 再说的细节，是 Builder 的一个强制前置步骤**：

> Builder 在生成 `.osm` 之前，必须对所有语义对象的端点做拓扑缝合（容差范围内的端点合并为同一个 node），再生成 lanelet。这一步的正确性直接决定地图能不能用，必须有专门的单元测试覆盖（"两条端点坐标一致但来自不同 `operationId` 的通道，Builder 输出的 `.osm` 里对应 node 是否为同一个 id"）。

### 踩坑记录（供后续实现参考，避免重复踩）

第一次实测时把所有 node 的 `lat`/`lon` 占位值统一填了 `'0'`，导致 `LocalCartesianProjector` 把全部点投影到同一坐标原点，路由图"看起来"连通只是因为所有点重合——**假阳性**。修正方法：占位 lat/lon 必须按局部坐标反算出可区分的经纬度（本 ADR 用 `lat = origin_lat + y/111320`, `lon = origin_lon + x/(111320·cos(origin_lat))` 简单反算），保证加载后坐标不退化，测试才有意义。

### 本次切片未覆盖，仍需后续验证

- **`local_x`/`local_y` 标签替换 lat/lon 的行为，实测确认不是基础 lanelet2 库的原生行为**——base 库的 Python 绑定只认 `lat`/`lon`，`local_x`/`local_y` 标签被完全忽略。之前引用的 Autoware 文档描述的是 `autoware_map_loader`（Autoware 自己的 C++ 组件）在加载时做的后处理替换，**不是 Lanelet2 通用规则**。这意味着：Builder 生成的 `.osm` 里 lat/lon 占位值必须自洽（哪怕不代表真实地理位置），因为除了 Autoware 的 loader 外，任何用 base lanelet2 库读这份文件的工具（包括你们自己写的校验脚本）看到的是投影后的 lat/lon 坐标，不是 local_x/local_y。**Builder 和 Validator 的实现必须使用与 Autoware map_loader 相同的坐标处理逻辑，不能各自实现一遍。**
- 双向通道拆成的两个反向 lanelet，本次只验证了"能分别加载成功"，未验证 Lanelet2 是否有原生的"互为反向配对"关系需要显式声明（比如 `adjacentLeft`/`adjacentRight` 或某种标签）——需要在实现 Builder 时针对官方文档/源码再核实一次。
- `turn_direction` 只做了格式层面的标签写入验证，未验证 Autoware 侧对该标签值的运行时消费逻辑。
- 本次未安装/未运行 `autoware_lanelet2_validation`（需要完整 ROS2 + Autoware 扩展构建环境，超出本次切片的时间预算），只验证了 base lanelet2 库层面的规则。**Autoware 专属规则**（`ele` 强制、`turn_direction` 强制、`MetaInfo` 建议）**仍需要在真实 Autoware 环境或至少 `autoware_lanelet2_extension` 环境中补测**，本 ADR 只是格式层面的必要条件，不是充分条件。

---

## 3. 坐标基准：Local（已由用户决策确认）

- Lanelet2 `.osm` 每个 node 写 `local_x`/`local_y`/`ele` 三个标签，`lat`/`lon` 属性必须存在（否则解析器崩），值可以任意但**同一份地图内部必须自洽**（见上方"踩坑记录"和"未覆盖"两节）
- `map_projector_info.yaml` 里 `projector_type: Local`
- 附带好处：无地理锚点，上云合规敞口最小
- 代价：机器人无 GNSS 自动初始定位 → 见下条

---

## 4. 充电桩 = 定位锚点（新增，非蓝图原有设计）

选择 Local 坐标后，机器人开机没有 GNSS 初始位姿。保安机器人的天然解法：**开机时停在充电桩上，充电桩已知位姿直接作为 NDT 初始位姿**。

后果：`CHARGING_DOCK` 从"六类对象之一"升级为**定位链路的起点**，MVP 里的关键路径对象，属性精度要求要高于其他任务点，需要新增 `isLocalizationAnchor` 标志和对应的 `BIZ-3xx` 质量门禁（没有定位锚点的地图禁止构建）。

---

## 5. 地图包结构需要按 Autoware 官方要求补全

`autoware_map_loader` 官方文档要求的目录结构，当前蓝图 8.3 节的清单不满足：

```
lanelet2_map.osm              # 矢量部分,由 Builder 生成,< 10MB
pointcloud_map.pcd            # NDT 定位底图,现场生成,不经过编辑,GB 级
pointcloud_map_metadata.yaml  # 分块时必需
map_projector_info.yaml       # projector_type: Local
```

**点云底图不应该走"上传到云再下发回同一园区"这条路**——它是原始扫描的确定性派生产物，本身就产生在现场。矢量部分（`.osm` + 约束文件 + 清单）走云端下发，点云底图现场生成、本地留存，靠清单里的 sha256 比对确认一致性。哈希链完整，4G 环境下需要传输的从 GB 级降到 MB 级。

### 用户确认：地图包实际是四件套，且"上传"覆盖新建图与复扫更新两种场景

用户直接确认"正常上传的内容包括 pcd、lanelet2 map、Trajectory、pcd map metadata"，且明确这既包括**最终交付给机器人的完整地图包**，也包括**复扫更新一个已存在园区时的标准打包内容**（两种场景是同一个四件套，不是分开走）。

对照上面 Autoware 官方要求的四个文件，唯一的出入是：官方要求里是 `map_projector_info.yaml`，用户描述的是 `Trajectory`。两者不冲突——`Trajectory` 是第五个真实存在、且**机器人端确有模块读取**的构件（用户已确认"机器人端真的有模块会读它"，具体是哪个模块、用来做什么，仍未确认，见第 6 节）。

**这对 M0 资产登记流程有一个之前没考虑到的推论**：复扫更新场景下，"上传"这个动作不是从一份空白开始的原始点云，而是**连带已有的上一版 `lanelet2_map.osm` + `pcd_map_metadata` 一起进来的**。M0 目前的资产登记 API（`/api/v1/gateway/assets`）和整个"点云是只读不可变事实资产"的设计，都是按"每次都是全新点云"假设的，没有考虑"这次登记的资产其实是对某个已存在地图的更新，且带着上一版矢量地图作为参考"这种情况。这个缺口本 ADR 只记录，不在本次纵向切片范围内展开设计。

### 用户确认：Trajectory 与 CHANNEL 各自独立部署，互不取代

追问"轨迹和工程师画的 CHANNEL 是什么关系"，用户确认是**两者都部署、各自服务不同目的**（例如轨迹用于重定位/回环校验，CHANNEL 用于 Lanelet2 规划路由）——不是"轨迹为保底路线"，也不是"画出 CHANNEL 后轨迹就被取代、不再需要"。

这对现有设计有两处具体修正：

1. **`Trajectory` 必须是 `MapPackage` 的第五个一等构件，需要独立的哈希字段**（如 `trajectorySha256`），跟 `pointcloudMapSha256`/`lanelet2Sha256`/`pointcloudMapMetadataSha256` 并列进清单。
2. **`TrajectoryKeyframe`（`packages/contracts`）目前的定位只是编辑期只读叠加图层**（蓝图 6.3 节类型定义、7.4 节事件模型都只把它当 `PointCloudManifest`/`ChunkManifest` 里的一个可视化字段），生命周期止于编辑会话。按今天的确认，它必须**存活到最终部署包**，M2 Builder 除了从编辑后的语义对象生成 `lanelet2_map.osm`，还要把原始轨迹数据一并打包进最终交付物、纳入哈希链——这是当前蓝图完全没有覆盖的一段流程，需要在 M2 设计阶段补上。

---

## 6. 仍未解决、需要产品决策的问题

1. **【待定,阻塞点已明确】禁行区/电子围栏/巡更点/拍照点/门岗这几类对象怎么建模，取决于"导航规划算法的分工"，该问题已提出但用户要求暂缓，尚未决定。** 已确认的事实和仍待确认的分支：
   - 机器人端**同时存在** Autoware 自带规划模块和团队自己实现的规划算法，不是二选一。
   - Autoware 自带规划模块（如 `behavior_velocity_planner`）**只读 Lanelet2 regulatory element，没有机制解析任意 JSON 文件**——这是本次核实的确定事实，不是推测。所以：
     - 如果禁行区这类约束要被 Autoware 自带模块尊重，就必须编进 `.osm` 本身。按 Lanelet2 官方原语（`LaneletPrimitives.md`），有两条候选路线：机器人只沿巡逻通道走时，Builder 生成 Lanelet2 时直接不让任何 lanelet 穿过禁行区即可，不需要额外建模；机器人也在开阔区域用 `Area` 图元自由巡逻时，禁行区要建模成 `Area` 里的一个"洞"（hole），这是官方文档明确支持的机制。
     - 如果禁行区/任务点这类约束是喂给团队自己实现的规划算法（不是 Autoware 原生消费），那 `campus_constraints.json` 这类旁路文件的方向是对的，格式应该跟该算法已有/在设计的输入契约对齐，不能是凭空设计的 schema。
   - **悬而未决、需要用户后续给出**：Autoware 自带规划算法和团队自研算法之间具体的分工边界（谁管车道级巡逻通道跟随，谁管禁行区避让/任务点调度/停靠桩对接），以及机器人是否会离开预定义通道在开阔区域自由巡逻。这两个问题任何一个没有答案，NO_GO_ZONE/GEOFENCE/TASK_POINT 这几类 MVP 对象的最终数据模型和 Builder 生成逻辑都无法定稿。
   - **不阻塞的部分**：本 ADR 第 2 节验证的"端点拓扑缝合"缺口对巡逻通道（CHANNEL）这类明确走 Lanelet2 的对象无条件成立，与这个待定问题无关，可以先推进契约修改。
2. **现场预处理工具（体素下采样 + LAZ 压缩 + 分片续传）完全不存在**，但已确认是 4G 现场上传的硬需求，且触及"点云只读不可变事实资产"这一冻结决策的起点定义（建议改为"回环后现场处理产物"，而非原始扫描输出）。
3. **上传内容的具体范围**（PCD+轨迹 vs 完整 rosbag）尚未从用户处得到最终确认，直接决定现场预处理工具的复杂度和上传体积量级。

---

## 附：本次切片的可复现产物

验证脚本与中间产物保存在会话 scratchpad（`m0-6-slice/` 目录），包括：
- `build_lanelet2_test.py` / `validate_lanelet2.py`：Lanelet2 映射规则验证脚本，含反证对照组
- `Dockerfile.potree`：PotreeConverter 2.0 源码编译 Dockerfile（供 `services/asset-worker/Dockerfile` 后续实现参考）
- `GlobalMap.las` / `octree/{metadata.json,octree.bin,hierarchy.bin}`：真实数据转换产物

这些是纵向切片验证用的一次性脚本，不是生产代码，不建议直接并入仓库；`Dockerfile.potree` 里验证过的多阶段构建思路和依赖清单（`git cmake build-essential libtbb-dev`）可以直接用于 M0-6 正式的 `services/asset-worker/Dockerfile`。
