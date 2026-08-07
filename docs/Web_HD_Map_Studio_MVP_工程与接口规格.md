# Web HD Map Studio MVP：工程、接口与质量门禁规格

## 1. 边缘优先的MVP部署架构

MVP 采用现场边缘优先、可私有部署的方式。实施工作站浏览器访问边缘服务；边缘服务与机器人协议网关在受控局域网中交换点云资产、构建任务和发布回执。浏览器不访问 ROS 计算图（项目使用 ROS 1），也不直接读写机器人地图目录。点云浏览可使用 Potree 等开源 WebGL 点云能力作为只读底图；最终地图构建和校验依赖 Lanelet2 的 OSM 数据格式与处理能力。[1] [2]

| 模块 | MVP 推荐实现 | 责任 | 关键约束 |
|---|---|---|---|
| Studio 前端 | React + TypeScript + Three.js/Potree 场景层 | 会话、三维编辑、属性表单、问题修复 | 只发送编辑操作，不生成 Lanelet2 XML |
| 业务与会话服务 | Spring Boot | 项目、点云资产、编辑锁、草稿、审计、质量结果 API | 与现有 Java 交付能力匹配 |
| 空间与版本库 | PostgreSQL + PostGIS | `POINTZ`、`LINESTRINGZ`、`POLYGONZ`、对象关系、版本差异 | 点云资产与地图草稿强绑定 |
| 点云资产服务 | 对象存储 + 点云切片/分块任务 | PCD 原件、三维分块、LOD 清单、哈希 | 原始点云不可变；浏览器仅取分块流 |
| 地图构建与校验服务 | 独立 Lanelet2 Builder Worker | 草稿导出、Lanelet2 编译、拓扑/业务/加载校验 | 只接受锁定点云版本的草稿 |
| 发布代理 | 边缘网关服务 | 原子安装、加载检查、回执、回滚 | 只接受已批准和已签名地图包 |

MVP 优先将业务服务、空间库、点云资产服务和构建 Worker 部署在实施笔记本或边缘工控机中。后续多园区协同再将项目/版本库上移到中心服务；点云和发布代理仍可保留在园区边缘。这样可以先控制网络依赖和初期基础设施成本。

## 2. 最小数据契约

### 2.1 核心实体

| 实体 | 必填字段 | 不可变约束 |
|---|---|---|
| `MapProject` | `id`、园区、机器人型号、坐标系、原点、状态 | 生效坐标基准不能被草稿修改 |
| `PointCloudAsset` | `id`、`sha256`、来源会话、坐标变换、分块清单、采集时间 | 上传后不可覆盖；重新建图只能新建资产版本 |
| `MapRevision` | `id`、项目、点云资产 ID、版本号、状态、编辑锁、基础版本 | 必须绑定单一 `PointCloudAsset` |
| `SemanticFeature` | `id`、类型、三维几何、属性、版本 ID、稳定业务 ID | 删除采用软删除并保留审计记录 |
| `FeatureRelation` | `id`、关系类型、源对象 ID、目标对象 ID、版本 ID | 关系只在同一草稿版本中生效 |
| `ValidationRun` | `id`、版本 ID、规则集版本、输入哈希、结果、问题列表 | 一次校验对应唯一草稿快照 |
| `MapPackage` | `id`、Lanelet2 哈希、点云哈希、清单、签名、兼容版本 | 只从已通过校验的草稿构建 |
| `DeploymentJob` | `id`、目标机器人、地图包、状态、回执、回滚源 | 一次发布有且仅有一个稳定回滚源 |

### 2.2 前端编辑协议

前端不提交完整地图文件，而是提交带幂等键的操作批次。每个操作带有 `revisionId`、`baseRevisionEtag`、`operationId`、`actorId`、时间戳和对象负载。服务端用 ETag 与编辑锁验证写入；版本不一致时返回冲突，前端显示“草稿已变化，请重新加载”，不能静默覆盖。

```json
{
  "revisionId": "rev-park-a-003",
  "baseRevisionEtag": "W/\"a19c\"",
  "operationId": "4c47b1b3-0c55-4a0a-a4f4-2c4f1f149d7e",
  "type": "feature.upsert",
  "feature": {
    "id": "channel-patrol-01",
    "kind": "PATROL_CHANNEL",
    "geometry": {
      "type": "LineString",
      "coordinates": [[121.2, 56.8, 1.14], [125.9, 58.4, 1.18]]
    },
    "properties": {"direction": "BIDIRECTIONAL", "widthMeters": 2.4, "speedLimitKph": 8}
  }
}
```

## 3. MVP API 与实时事件

| API | 方法 | 调用方 | 返回或作用 |
|---|---|---|---|
| `/api/v1/map-sessions/{id}` | `GET` | APP、Web | 获取项目、点云版本、草稿、校验、发布摘要 |
| `/api/v1/map-sessions/{id}/revisions` | `POST` | Web | 以指定点云资产创建草稿并申请编辑锁 |
| `/api/v1/revisions/{id}/lock` | `POST` / `DELETE` | Web | 获取、续期或释放独占编辑锁 |
| `/api/v1/revisions/{id}/point-cloud/manifest` | `GET` | Web | 获取分块、LOD、坐标系、轨迹与关键帧清单 |
| `/api/v1/revisions/{id}/operations` | `POST` | Web | 提交语义对象和关系操作批次 |
| `/api/v1/revisions/{id}/features` | `GET` | Web | 获取草稿对象、关系和 ETag |
| `/api/v1/revisions/{id}/validations` | `POST` | Web | 冻结草稿快照并创建校验任务 |
| `/api/v1/validation-runs/{id}` | `GET` | APP、Web | 获取分层校验结果、问题与三维定位 |
| `/api/v1/revisions/{id}/builds` | `POST` | 平台内部 | 构建 Lanelet2 候选地图包；不向前端开放直接调用 |
| `/api/v1/map-packages/{id}` | `GET` | APP、Web | 获取候选包、哈希、清单、构建状态 |
| `/api/v1/deployment-jobs/{id}` | `GET` | APP、Web只读 | 获取发布、加载、回滚回执 |

浏览器连接 `wss://edge-gateway.local/api/v1/revisions/{revisionId}/events` 订阅事件。MVP 事件仅包括 `revision.lock_changed`、`revision.saved`、`validation.progress`、`validation.completed`、`build.progress` 与 `deployment.status`。编辑操作不依赖 WebSocket 成功才持久化，仍以 REST 幂等提交为准；WebSocket 只用于状态回传和前端提示。

## 4. 质量门禁规则集

质量门禁必须由服务端 Worker 在冻结的草稿快照上执行。前端不能改变规则结果，仅能显示、定位和创建复检请求。

| 层级 | 规则编号示例 | MVP 检查 | 严重度 | 失败后的系统行为 |
|---|---|---|---|---|
| 输入一致性 | `INPUT-001` | 点云哈希、项目坐标系、原点、机器人型号齐全且匹配 | 阻塞 | 禁止进入编辑或构建 |
| 三维几何 | `GEO-101` | 贴地对象高程置信度、通道最小长度、区域闭合、区域自相交、对象超出点云覆盖范围 | 阻塞/警告 | Web 相机定位到对象或锚点 |
| 拓扑 | `TOPO-201` | 通道端点连接、方向兼容、孤立通道、任务点关联通道 | 阻塞 | 禁止提交审核 |
| 业务安全 | `BIZ-301` | 禁行区与通道冲突、限速值范围、充电点/停靠点安全范围、巡更点可达 | 阻塞 | 返回对象与规则详情 |
| Lanelet2 构建 | `LL2-401` | OSM XML 生成、Lanelet2 解析、属性完整性 | 阻塞 | 不生成可发布地图包 |
| Autoware 预加载 | `AW-501` | 候选地图包完整性、Autoware 加载和基础健康回执 | 阻塞 | APP 禁止批准发布 |

MVP 的“可提交审核”条件是没有阻塞项；“可由 APP 批准发布”的条件是没有阻塞项、Lanelet2 构建成功、Autoware 预加载通过，并且点云、草稿、质量结果和地图包的哈希链完整。

## 5. 版本、审批与回滚边界

| 动作 | Web HD Map Studio | 实施部署 APP | 服务端/网关 |
|---|---|---|---|
| 创建草稿 | 可执行 | 只读状态 | 记录点云绑定和编辑锁 |
| 保存语义对象 | 可执行 | 不可执行 | 写入审计和版本增量 |
| 提交质量校验 | 可执行 | 展示摘要 | 冻结草稿快照并运行规则 |
| 构建候选包 | 请求触发、只读结果 | 只读结果 | Lanelet2 Builder 生成包与清单 |
| 批准发布 | 不可执行 | 可执行 | 验证审批、签名、下发工单 |
| 原子安装和回滚 | 不可执行 | 仅发起/查看 | 发布代理执行，机器人回执 |

## 6. MVP 实施路线与退出标准

| 里程碑 | 范围 | 交付物 | 退出标准 |
|---|---|---|---|
| M0：数据链路打通 | APP 会话创建、点云资产登记、三维分块预处理、Web 只读加载 | 能在工作站打开真实园区点云、轨迹和坐标基准 | 点云哈希、坐标系与轨迹叠加一致 |
| M1：单人三维编辑闭环 | 草稿锁、通道/区域/任务点编辑、自动保存、问题定位 | 一个园区草稿可保存并导出编辑操作记录 | 关键对象能在三维空间准确重开和修改 |
| M2：质量与构建闭环 | 服务端规则、Lanelet2 构建、错误回传、候选包摘要 | 能从问题定位到修复再复检 | 无阻塞草稿可稳定构建 Lanelet2 包 |
| M3：交付闭环 | APP 读取质量摘要、审批、发布代理回执、回滚 | 首个机器人通过完整项目交付 | Autoware 成功加载；失败能自动回滚且可追溯 |

MVP 研发顺序应严格遵循 M0→M1→M2→M3。不要在 M0/M1 阶段投入复杂协同、地图模板市场、自动语义推断或广义 GIS 能力；这些能力只有在首个园区闭环稳定后才具有投资价值。

## 7. 建议的首个验收用例

选择一个边界清晰、包含道路转角、门岗、充电点、禁行区和低速减速区域的园区。工程师完成一次 LIO-SAM 建图后，APP 创建地图会话；Web 使用直接三维点云画布绘制两条相连巡逻通道、一个禁行区、一个限速区、三个巡更点和一个充电点；服务端发现并定位一次人工构造的通道断连问题；工程师修复后通过所有门禁；APP 批准发布；机器人完成 Autoware 加载；最后执行一次回滚演练。该用例覆盖了 MVP 最高风险的资产绑定、三维编辑、质量定位、构建发布和可恢复性。

## 参考资料

[1]: https://github.com/potree/potree "Potree：开源WebGL大规模点云浏览器"
[2]: https://github.com/fzi-forschungszentrum-informatik/Lanelet2 "Lanelet2：自动驾驶高清地图处理框架"
