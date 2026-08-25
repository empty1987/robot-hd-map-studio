# M2:质量与 Lanelet2 闭环 设计规格

## 背景与目标

M1 已交付单人直接 3D 编辑的完整能力:五类语义对象、编辑锁、幂等操作协议、自动保存与冲突处理,并有真实全栈 e2e 证据。但草稿目前**没有任何质量判定**,也**从未变成过 Lanelet2 `.osm`**——蓝图对这一步只有一句话("Builder Worker 从冻结草稿生成 Lanelet2 `.osm`"),而 ADR-0001 的纵向切片实测证实这条路上有一个必须处理的强制前置步骤(端点拓扑缝合),否则生成的地图在 Autoware 眼里是断开的。

M2 的目标是打通"编辑 → 校验 → 定位问题 → 修复 → 复检 → 构建候选包"这个闭环,交付蓝图 10 节定义的 M2 退出条件:

> 人为注入的通道断连、禁行冲突、坐标错误均能被阻断并精确定位。

## 前置阅读(强制)

- **[ADR-0001](../../adr/0001-lanelet2-mapping-vertical-slice.md)** —— 必读。第 2 节的"连通性判定严格按 node id"是本规格全部 Builder 设计的事实基础;第 4 节的定位锚点、第 5 节的四件套与 Trajectory 独立哈希,都直接进入本规格的规则集与包清单。
- 蓝图第 8 节(质量门禁、构建、发布与回滚)、第 10 节(里程碑验收)。

## 已确认的产品决策

**ZONE 只做几何校验,不编进 `.osm`。** ADR-0001 第 6 节记录的"禁行区/电子围栏/巡更点怎么建模"取决于 Autoware 自带规划模块与团队自研算法的分工边界,该决策仍未给出。M2 不等这个决策:CHANNEL 走 Lanelet2 是无条件成立的,拓扑缝合、几何/拓扑校验、Builder 生成 lanelet、包清单哈希链都不依赖它。ZONE 在 M2 只参与几何校验(自交、闭合)和空间冲突判定(通道穿过禁行区),不产生任何 Lanelet2 图元。ZONE 的语义映射留给决策明确后的独立切片。

## 范围边界

**做**:

1. 快照冻结机制(`revision_snapshot` 表 + 确定性哈希)
2. `ValidationModule`(studio-api):校验任务触发、问题记录、摘要聚合、状态机
3. `PackageModule`(studio-api):构建状态、清单、哈希链
4. `services/map-worker`(新建 Python 服务):四层校验规则 + 拓扑缝合 + `.osm` 生成 + lanelet2 回读验证
5. 前端 `validation-panel` 模块:质量摘要、问题列表、点击问题三维定位
6. 契约扩展 + V4 数据库迁移
7. 完整 e2e 验收剧本

**不做**:

- 包签名——签名与审批绑定,属于 M3 `ApprovalModule`;M2 清单里 `signature` 字段留空
- 发布、回滚、Autoware 加载回执——M3
- ZONE / TASK_POINT 编进 `.osm`——产品决策暂缓(见上)
- 通道中间交叉点缝合——只缝端点,理由见"拓扑缝合"节
- `autoware_lanelet2_extension` 真实验证——M3 真机加载才是充分条件
- 复扫更新场景(带上一版 `.osm` 一起登记)——ADR-0001 第 5 节记录的 M0 资产登记缺口,不在本里程碑
- 现场预处理工具(体素下采样/LAZ 压缩/分片续传)——ADR-0001 第 6 节第 2 项

## 架构

### 新增服务:`services/map-worker`(Python)

蓝图 9.1 列的服务名是 `lanelet2-builder`。本规格**有意偏离**这个命名,合并为一个 `map-worker` 服务,暴露校验与构建两个端点。

理由:ADR-0001 明确要求"Builder 和 Validator 的实现必须使用与 Autoware map_loader 相同的坐标处理逻辑,不能各自实现一遍"。拆成两个容器会让这份逻辑要么重复实现(必然漂移,而漂移的表现是"校验说连通、Autoware 说断开"这种最难查的问题),要么额外引入一套内部 Python 包的发布流程。两者都不值得在 M2 阶段付出。蓝图 1.2 节的冻结决策是"`lanelet2-builder` 必须与 `studio-api` 分进程/分容器",这一条本规格严格遵守;服务叫什么名字不在冻结范围内。

```text
services/map-worker/
  app/
    coordinates.py           # ★ 唯一的坐标处理实现(lat/lon 反算、局部坐标)
    geometry.py              # shapely 封装:自交、闭合、相交、端点距离
    features.py              # GeoJSON 解析 → 内部几何模型
    validation/
      rules_input.py         # INPUT-0xx
      rules_geometry.py      # GEO-1xx
      rules_topology.py      # TOPO-2xx
      rules_business.py      # BIZ-3xx
      runner.py              # 规则编排、问题聚合
    building/
      stitching.py           # ★ 拓扑缝合(M2 最高风险算法)
      osm_writer.py          # 手写 XML 生成
      verifier.py            # ★ 用官方 lanelet2 库回读验证 → LL2-4xx
      packaging.py           # 地图包清单 + 哈希
    api.py                   # POST /internal/validate, POST /internal/build
```

**技术栈:Python + 官方 lanelet2 wheel。** 规模决定性能不是决策因素(一个园区几十条通道、几百个 node,Python 与 C++ 的差异远低于容器冷启动时间),而 C++ 源码构建要拉完整 ROS2/colcon 链——M0-6 已在 PotreeConverter 上付过一次原生工具链的学费(apt 包名不存在、`argv[0]` 反解崩溃、vendor 的 `liblaszip.so` 要单独拷)。拓扑缝合是本里程碑最高风险的算法且需要密集的参数化测试,Python + pytest 的迭代速度是实际收益。

**生成不用 lanelet2 库,回读才用。** ADR-0001 实测证实 base 库的 Python 绑定只认 `lat`/`lon`,`local_x`/`local_y` 标签被完全忽略(那是 Autoware `map_loader` 的后处理行为)。因此写不出 Autoware 需要的文件,生成必须是自己精确控制的 XML 构造。lanelet2 库不可替代的价值在回读验证:加载生成物、构建路由图、断言应连通的确实连通——这正是 ADR 证实的最高风险点。

### studio-api 新增两个模块

| 模块 | 职责 | 不做 |
|---|---|---|
| `ValidationModule` | 快照冻结、`ValidationRun` 状态机、问题记录、摘要聚合 | 不做任何几何计算 |
| `PackageModule` | 构建状态、清单组装、哈希链完整性 | 不做几何计算,不做签名 |

两者都只做存储与编排。所有几何与 Lanelet2 逻辑在 map-worker。

### 调度方式

沿用 asset-worker 已确立的模式:**同步 HTTP 内部端点 + 数据库状态**。studio-api 先建 `ValidationRun`(`status=RUNNING`)再同步调用 Worker,Worker 处理完返回结果,studio-api 回写。前端轮询 `ValidationRun` 状态。

不引入消息队列。蓝图第 9 节写的是"通过队列或 Job API 被 API 调用",未强制队列;M2 规模下同步 HTTP 足够,且与现有 asset-worker 模式一致,不增加运维面。

**Worker 无状态,不连数据库。** 全部持久化由 studio-api 负责,与 asset-worker 现有边界一致。

## 全局约束

1. **`coordinates.py` 是 lat/lon 反算的唯一实现。** 校验与构建都从这里导入,不允许各自实现一遍。ADR-0001 踩坑记录:占位 lat/lon 全填相同值会让 `LocalCartesianProjector` 把所有点投影到同一坐标,产生假阳性连通。公式:`lat = origin_lat + y / 111320`,`lon = origin_lon + x / (111320 * cos(origin_lat))`。
2. **端点容差是单一常量,校验与构建共用。** TOPO-201("这两个端点算相连")与 `stitching.py`("这两个端点合并成一个 node")必须是同一个判据,否则会产生"校验通过但生成的地图断开"。默认 0.5m。
3. **`ValidationRun` 与 `MapPackage` 只能指向不可变快照。** 绝不允许指向可变工作副本。构建必须复用校验用的同一个 `snapshot_id`,不重新读草稿。
4. **规则阈值全部可配置**,默认值集中在 Worker 配置,不硬编码在规则函数体内。
5. **规则集版本号**(`2026.1`)写进 `ValidationRun` 和包清单,规则变更可追溯。
6. **前端不改校验结论。** `validation-panel` 只展示、定位、发起复检,不修改任何"通过/失败"判定(CLAUDE.md 模块边界)。
7. **哈希链完整性**:`PointCloudAsset.sha256` → `revisionSnapshotHash` → `validationRunId` → `lanelet2Sha256` → 包清单。任何一环缺失视为错误。

## 数据流

### 快照冻结

前端点"提交校验",studio-api 在**一个事务内**:

1. 读取当前草稿全部存活对象与关系(`deleted_at IS NULL`)
2. 序列化为规范化 JSON(键排序、坐标定长格式化——保证同样内容必然产生同样哈希)
3. `revisionSnapshotHash = sha256(规范化JSON)`
4. 整份快照 JSON 写入 `revision_snapshot`(不可变,只增不改)
5. 建 `validation_run` 行,外键指向该快照,`status=RUNNING`

**为什么存整份快照而不只存哈希**:构建阶段必须用与校验完全相同的输入。只存哈希、构建时重新读草稿,会导致"校验通过的内容"与"构建的内容"可能不是同一份,哈希链就断了。存整份是 `MapPackage` 可追溯性的基础。

用户在校验期间继续编辑草稿,不影响本次运行的结论。

### 校验

```
Web 点"提交校验"
  → studio-api:冻结快照 → 建 ValidationRun(RUNNING) → 同步调 map-worker
  → map-worker:读快照 → 跑 INPUT/GEO/TOPO/BIZ 四层规则 → 返回 issues[]
  → studio-api:写 validation_issue 行 → 聚合摘要 → ValidationRun(PASSED/BLOCKED)
  → Web 轮询到结果 → validation-panel 列出问题
  → 点击问题 → 相机飞到 anchor + 高亮对象
```

### 构建(仅当 `ValidationRun.status = PASSED`)

```
Web 点"构建地图包"
  → studio-api:建 MapPackage(BUILDING),绑定同一个 snapshot + validationRunId
  → map-worker:读同一份快照 → 拓扑缝合 → 生成 .osm
      → 用官方 lanelet2 库回读验证(LL2-4xx)
      → 失败:返回 issues,MapPackage=FAILED,不产出文件
      → 成功:上传 .osm 到 MinIO,算 sha256,组装清单
  → studio-api:写清单 → MapPackage=READY
```

## 校验规则集(版本 `2026.1`)

严重度:BLOCKING(阻塞构建)/ WARNING(不阻塞)。

### INPUT-0xx 输入一致性(全部 BLOCKING)

| Code | 规则 | 锚点 |
|---|---|---|
| INPUT-001 | 草稿绑定的 `pointCloudAssetId` 存在,且 sha256 与会话记录一致 | 点云包围盒中心 |
| INPUT-002 | 坐标基准(srid + origin)存在且非空 | 点云包围盒中心 |

### GEO-1xx 三维几何

| Code | 规则 | 严重度 | 锚点 |
|---|---|---|---|
| GEO-101 | 顶点数达标(CHANNEL/FACILITY ≥2,ZONE ≥3) | BLOCKING | 对象几何中心 |
| GEO-102 | 相邻顶点不重复(零长度线段) | BLOCKING | 违规顶点 |
| GEO-103 | ZONE 多边形不自交 | BLOCKING | 自交点 |
| GEO-104 | ZONE 闭合(首尾点一致) | BLOCKING | 首点 |
| GEO-105 | 对象落在点云包围盒范围内 | WARNING | 越界顶点 |
| GEO-106 | CHANNEL 总长度 ≥ 阈值(默认 1.0m) | BLOCKING | 对象几何中心 |

GEO-105 定为 WARNING:点云边缘可能确实需要绘制,不应硬阻断。

### TOPO-2xx 拓扑(全部 BLOCKING)

| Code | 规则 | 锚点 |
|---|---|---|
| TOPO-201 | 通道端点连通性:端点在容差内应视为相连,孤立端点报问题 | 断开处两端点中点 |
| TOPO-202 | 孤立通道:不与任何其他通道相连 | 通道几何中心 |
| TOPO-203 | WAYPOINT 到最近通道距离 ≤ 阈值(默认 3.0m) | 任务点坐标 |
| TOPO-204 | DOCK 到最近通道距离 ≤ 阈值(默认 3.0m) | 停靠点坐标 |

TOPO-201 覆盖退出条件的"通道断连"。锚点取断开处中点——这是选择"对象 ID + 三维锚点"契约形状的直接原因:只有对象 ID 无法定位到断点。

### BIZ-3xx 业务安全(全部 BLOCKING)

| Code | 规则 | 锚点 |
|---|---|---|
| BIZ-301 | 至少一个 DOCK 标记 `isLocalizationAnchor` | 点云包围盒中心 |
| BIZ-302 | 定位锚点唯一(多个报问题) | 各锚点坐标 |
| BIZ-303 | CHANNEL 限速在合法范围(0 < v ≤ 上限) | 通道几何中心 |
| BIZ-304 | 通道不穿过禁行区(几何相交判定) | 相交段中点 |

BIZ-301/302 来自 ADR-0001 第 4 节:选择 Local 坐标后机器人没有 GNSS 初始位姿,充电桩已知位姿是 NDT 初始位姿的来源,`CHARGING_DOCK` 是定位链路起点,没有定位锚点的地图禁止构建。

**BIZ-303 的限速上限默认值需要在实现前从用户处确认**(保安巡逻机器人的实际最高速度)。实现时先取一个明确标注为占位的默认值(如 20 km/h)写在 Worker 配置里,并在该配置项注释中标注"待产品确认";这不阻塞 M2 实现,因为规则逻辑与具体阈值无关。

BIZ-304 是 ZONE 决策暂缓后保留的部分:纯几何相交判定,不依赖"禁行区怎么编进 `.osm`"。禁行区不进 `.osm`,但通道穿过禁行区仍然是必须阻断的错误。覆盖退出条件的"禁行冲突"。

### LL2-4xx 构建期(全部 BLOCKING,仅构建阶段运行)

| Code | 规则 |
|---|---|
| LL2-401 | 生成的 `.osm` 能被官方 lanelet2 库无警告加载 |
| LL2-402 | 路由图连通性与缝合前的拓扑预期一致 |
| LL2-403 | 每个 node 有 `ele` 标签(Autoware 要求) |
| LL2-404 | lat/lon 占位值不退化(不允许全部相同) |

LL2-403/404 是 ADR-0001 明确记录的 Autoware 专属要求,用静态检查覆盖。**不引入 `autoware_lanelet2_extension`**:ADR 指出 base 库验证是必要条件不是充分条件,但装了 extension 仍然不是充分条件——只有真机加载才是,而那正是 M3 的退出条件。extension 实际要验的规则就这几条,写成静态检查是几十行代码,不值得为确认三个标签存不存在拖进整个 ROS2 栈(镜像从 ~200MB 涨到 2GB+,构建从分钟级到十分钟级,且每次迭代都付这个成本)。若 M3 真机加载暴露出静态检查漏掉的规则,那时有真实失败案例指导,比现在猜测准确。

### 退出条件覆盖核对

| 退出条件要求 | 覆盖规则 |
|---|---|
| 通道断连能被阻断并精确定位 | TOPO-201(锚点=断开处中点) |
| 禁行冲突能被阻断并精确定位 | BIZ-304(锚点=相交段中点) |
| 坐标错误能被阻断并精确定位 | INPUT-001 / INPUT-002 / GEO-105 |

## 拓扑缝合

ADR-0001 第 2 节实测证实:Lanelet2 路由图的邻接关系**完全由是否共享同一个 node id 决定**,坐标碰巧相同没有任何意义。而当前契约里每个对象独立存自己的坐标数组,跨对象没有共享点概念。因此缝合是 Builder 的**强制前置步骤**,不是优化。

### 算法

```
输入:快照里所有 CHANNEL 的 LineString 坐标数组

1. 收集全部端点(每条通道的首点和尾点)
2. 空间聚类:两端点距离 ≤ 容差(默认 0.5m,与 TOPO-201 共用常量)归为一簇
3. 每簇分配一个 node id,坐标取簇内均值
4. 中间顶点各自独立分配 node id(不参与缝合)
5. 生成 lanelet 时,首尾引用簇的 node id
```

### 只缝端点,不缝中间交叉点

中间点相交是"交叉路口"语义,需要把通道打断重组,复杂度高一个量级。MVP 阶段园区巡逻通道以端点相接为主。本规格明确不做中间交叉缝合,留作后续切片。

### 必须覆盖的测试(ADR-0001 点名要求)

- 两条端点坐标一致但来自不同 `operationId` 的通道 → 输出 `.osm` 里对应 node 必须是**同一个 id**
- 端点距离刚好超过容差 → 必须是**两个不同 node id**
- 三条通道端点汇聚一点 → 合并为**一个** node
- 缝合后坐标取簇内均值,不是任选其一
- **反证**:关掉缝合,LL2-402 路由图连通性断言必须失败

最后一条防止"缝合代码写错但测试照样绿"——M1 已用 `git stash` 反证方式抓到过两个真实缺陷,方法有效。

## 契约扩展

### 新增 schema(`packages/contracts/openapi/studio-api.yaml`)

```yaml
ValidationRun:
  id, revisionId, snapshotHash, ruleSetVersion
  status: RUNNING | PASSED | BLOCKED | FAILED
  startedAt, finishedAt
  summary: { blockingCount, warningCount, byLayer }

ValidationIssue:
  id, validationRunId, code
  severity: BLOCKING | WARNING
  message
  featureId?        # 可选:跨对象问题无此字段
  anchor: {x,y,z}   # 必填:相机飞行目标

MapPackage:
  id, revisionId, validationRunId, snapshotHash
  status: BUILDING | READY | FAILED
  manifest?, failureReason?

MapPackageManifest:
  schemaVersion, mapPackageId, projectId, revisionId
  pointCloudSha256, lanelet2Sha256
  trajectorySha256, pointCloudMetadataSha256
  coordinateReference: { srid, origin }
  validationRunId, validationRuleSetVersion
  lanelet2Uri
  signature: null   # M2 留空,M3 填
```

`trajectorySha256` 来自 ADR-0001 第 5 节的用户确认:Trajectory 与 CHANNEL 各自独立部署、互不取代,必须作为地图包的一等构件进入哈希链。

**两个 `FAILED` 的语义必须区分清楚**(同名不同义,实现时容易混淆):

| 状态 | 含义 |
|---|---|
| `ValidationRun.status = BLOCKED` | 规则正常跑完,存在阻塞项。这是**业务结论**,用户需要去修问题 |
| `ValidationRun.status = FAILED` | 校验运行本身出错(Worker 崩溃、超时、快照读取失败)。这是**系统故障**,用户重试即可,不代表草稿有问题 |
| `MapPackage.status = FAILED` | 构建失败,包含两种情况:LL2-4xx 校验不通过(业务结论,`failureReason` 带 issues),或构建过程出错(系统故障) |

### 新增错误码

`VALIDATION_RUN_NOT_FOUND`、`VALIDATION_NOT_PASSED`(未通过校验就请求构建)、`BUILD_FAILED`、`SNAPSHOT_NOT_FOUND`

### 新增端点

| 方法 | 路径 | 角色 |
|---|---|---|
| POST | `/map-sessions/{id}/revision/validate` | MAP_EDITOR |
| GET | `/validation-runs/{id}` | MAP_EDITOR / MAP_REVIEWER |
| GET | `/validation-runs/{id}/issues` | MAP_EDITOR / MAP_REVIEWER |
| POST | `/map-sessions/{id}/revision/build` | MAP_EDITOR |
| GET | `/map-packages/{id}` | MAP_EDITOR / MAP_REVIEWER |

### map-worker 内部契约

```
POST /internal/validate
  { snapshotId, snapshotContent, pointCloudMeta }
  → { issues: [...], summary: {...} }

POST /internal/build
  { snapshotId, snapshotContent, pointCloudMeta, validationRunId }
  → { osmObjectKey, lanelet2Sha256, issues: [...] }
    # issues 非空表示 LL2 校验失败,不产出文件
```

## 数据库迁移(V4)

```sql
revision_snapshot   -- id, revision_id, snapshot_hash, content(TEXT), created_at
                    -- 不可变,只增不改
validation_run      -- id, revision_id, snapshot_id, rule_set_version,
                    -- status, summary(TEXT), started_at, finished_at
validation_issue    -- id, validation_run_id, code, severity, message,
                    -- feature_id(可空), anchor_x, anchor_y, anchor_z
map_package         -- id, revision_id, validation_run_id, snapshot_id,
                    -- status, manifest(TEXT), failure_reason, created_at
```

沿用 M1-2 已确立的约定:JSON 存 TEXT 不用 JSONB;不建 PostGIS geometry 列(空间计算全在 Worker,数据库不参与几何判定)。

## 前端 `validation-panel`

按 CLAUDE.md 的模块边界:质量摘要、问题列表、定位跳转;**不改校验结果**。

- 复用 M1 已建立的 store 订阅模式,不重新发明状态管理
- 点击问题 → 复用已有相机控制飞到 `anchor` → 高亮 `featureId` 对应对象
- 轮询 `ValidationRun` 状态(与 M0 `useManifest` 的退避轮询同一模式)

## 测试策略

| 层 | 覆盖 |
|---|---|
| Python 单元(pytest) | 每条规则函数;拓扑缝合全部用例含反证;坐标反算;GeoJSON 解析 |
| Worker 合约 | 固定夹具 → 产出可被官方 lanelet2 库解析的 `.osm`;issue schema 稳定 |
| Java 集成 | 快照冻结原子性与哈希确定性、`ValidationRun` 状态机、未通过校验禁止构建、哈希链完整性、权限边界 |
| 前端组件(Vitest) | validation-panel 渲染、问题点击 → 相机定位 |
| 真实 e2e(Playwright) | 下方验收剧本 |

### e2e 验收剧本(直接对应退出条件)

1. 注入通道断连 → 校验 BLOCKED → TOPO-201 出现在列表 → 点击 → 相机飞到断点 → 修复 → 复检 PASSED
2. 注入通道穿过禁行区 → BIZ-304 阻断并定位
3. 注入坐标错误(点云哈希不符)→ INPUT-001 阻断
4. 全绿后构建 → MapPackage READY → 清单哈希链完整

## 子阶段拆分

严格顺序,每片独立可验收。

| 子阶段 | 范围 | 验收 |
|---|---|---|
| **M2-1** | 契约扩展 + V4 迁移 + `ValidationModule` 骨架(快照冻结、状态机、端点) | 快照哈希确定性、状态机转移、权限边界的集成测试通过 |
| **M2-2** | map-worker 服务骨架 + 几何/坐标基础层 + INPUT/GEO 规则 | Docker 镜像构建成功;规则单元测试;端到端跑通一次校验 |
| **M2-3** | TOPO + BIZ 规则 | 通道断连、禁行冲突能被抓到并给出正确锚点 |
| **M2-4** | 前端 `validation-panel` + 问题三维定位 | 点击问题相机飞到锚点;修复—复检闭环的真实 e2e |
| **M2-5** | 拓扑缝合 + `.osm` 生成 + lanelet2 回读验证 | ADR 点名的缝合测试全部通过(含反证) |
| **M2-6** | `PackageModule` + 清单 + 哈希链 + 构建 e2e | 完整验收剧本 4 项通过 |

M2-5 是技术风险最高的一片,但放在校验闭环之后:M2-4 完成时已有"修复—复检"的完整反馈回路,做缝合时可以用真实数据快速验证。

## 交给后续里程碑的契约

- `MapPackageManifest` 的字段集是 M3 `ApprovalModule` 与 `release-agent` 的固定输入;M3 只填 `signature`/`approvedBy`/`approvedAt`,不改其余字段语义。
- `coordinates.py` 的 lat/lon 反算实现是 M3 真机验证出现坐标问题时的**唯一排查点**;若 Autoware 加载后坐标不对,先查这里,不要在两处分别修。
- `validation_issue.anchor` 的三维锚点约定(必填)是 M3 APP 端展示质量摘要时复用的定位契约。
- ZONE 的 Lanelet2 语义映射、通道中间交叉缝合、复扫更新场景、现场预处理工具,四项均为已知缺口,各自需要独立设计决策,不要在 M3 里顺手实现。
