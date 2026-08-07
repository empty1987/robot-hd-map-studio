# Web HD Map Studio 完整方案与 Claude Code 实施蓝图

**文档状态：** 供研发启动与 Claude Code 分阶段实现使用。  
**适用对象：** 产品、前端、Java 后端、机器人/Autoware 工程师、算法支持与地图工程师。  
**部署目标：** 园区轮式保安机器人；Autoware 技术框架；LIO-SAM 产生三维点云与轨迹；边缘优先、可私有部署。  

---

## 目录

1. [产品目标与不可变决策](#1-产品目标与不可变决策)
2. [双端产品边界与业务闭环](#2-双端产品边界与业务闭环)
3. [目标架构与部署策略](#3-目标架构与部署策略)
4. [完整功能地图与版本范围](#4-完整功能地图与版本范围)
5. [直接三维点云编辑器规格](#5-直接三维点云编辑器规格)
6. [领域模型、存储模型与版本策略](#6-领域模型存储模型与版本策略)
7. [服务接口、事件与权限契约](#7-服务接口事件与权限契约)
8. [质量门禁、构建、发布与回滚](#8-质量门禁构建发布与回滚)
9. [工程结构与技术选型](#9-工程结构与技术选型)
10. [MVP 进度规划与验收](#10-mvp-进度规划与验收)
11. [MVP 后版本规划](#11-mvp-后版本规划)
12. [测试、安全与运维要求](#12-测试安全与运维要求)
13. [Claude Code 实施指令](#13-claude-code-实施指令)

---

## 1. 产品目标与不可变决策

### 1.1 产品定义

Web HD Map Studio 是运行在实施笔记本或边缘工控机大屏浏览器中的**专业高清语义地图生产工作台**。它把 LIO-SAM 产生的三维点云、轨迹和坐标基准转化为可审计的园区语义地图草稿，并经服务端构建为 Lanelet2 地图包。它不替代 Android 实施部署 APP，也不承担机器人控制。

> **一句话边界：APP 管“交付过程与地图发布”，Web 管“地图内容生产与问题修复”，机器人只接受经过审批的地图包。**

平台的首要目标不是做通用 GIS，也不是复刻城市道路级 HD Map 全功能编辑器，而是稳定覆盖园区轮式保安机器人交付中最常见的“通行—约束—任务—版本”四类地图资产，并确保每一次发布可追溯、可验证、可回滚。

### 1.2 已冻结的设计决策

| 决策 | 结论 | 原因与实施约束 |
|---|---|---|
| 主编辑模式 | **直接 3D 点云工作流** | 不建设 2D 栅格或俯视编辑页；相机可切到正交投影，但仍处于同一三维坐标空间。 |
| 点云职责 | 点云为只读、不可变事实资产 | 只允许新建点云版本；任何地图草稿必须绑定点云哈希、坐标系与原点。 |
| 最终交付格式 | Lanelet2 `.osm` + 已签名地图包清单 | 浏览器编辑协议和 GeoJSON 只用于交互，不得成为发布事实标准。Lanelet2 提供自动驾驶地图数据结构与 OSM XML 读写能力。[2] |
| 发布权 | 仅实施部署 APP / 交付审批端可发起 | Web 只能提交草稿、发起校验和查看构建结果，不能发布或回滚机器人地图。 |
| ROS 边界 | 浏览器绝不直连 ROS 2 DDS | 机器人网关是唯一受控入口；地图平台只交换资产、构建请求和状态回执。 |
| 协同策略 | MVP 单草稿独占锁 | 先保证版本可追溯和无冲突；CRDT、实时协同和分支合并留到后续版本。 |
| 部署策略 | 园区边缘优先、可私有部署 | 首版可以在实施工作站或边缘工控机运行，降低现场对云和公网的依赖。 |

### 1.3 非目标

首版及其工程骨架不得提前包含全自由度三维建模、点云修补、多人实时协作、在线 AI 自动标注、复杂多楼层室内地图、城市道路全量交通规则、浏览器编辑 Lanelet2 XML、Web 直控机器人，或从 Web 绕过 APP 发起地图发布。这些能力都可以在后续阶段评估，但不能阻塞首个园区交付闭环。

---

## 2. 双端产品边界与业务闭环

### 2.1 产品职责矩阵

| 维度 | Android 实施部署 APP | Web HD Map Studio | 边缘平台 / 机器人网关 |
|---|---|---|---|
| 核心用户 | 现场实施人员、交付负责人 | 地图工程师、算法支持、资深实施人员 | 系统服务 |
| 核心对象 | 机器人、部署任务、地图会话、审批、发布工单 | 点云资产、语义对象、关系、草稿、问题 | 资产、版本、构建、安装、加载回执 |
| 可写权限 | 作业状态、审批、发布、回滚请求 | 语义地图草稿、关系、修复说明 | 数据持久化、构建、签名、原子安装 |
| 不可做的事 | 精细勾绘、对象拓扑编辑、Lanelet2 关系编辑 | 发布地图、回滚地图、操作 ROS 2 节点 | 绕过质量门禁或审批 |
| 主要设备 | Android 横屏工业平板 | 鼠标键盘优先的大屏浏览器 | 工控机或机器人网关 |

### 2.2 端到端状态流

地图会话是双端共同语言。每个会话有唯一 `mapSessionId`，依次经历 `ASSET_INGESTED → EDITING → VALIDATING → READY_FOR_APPROVAL → APPROVED → DEPLOYING → DELIVERED` 状态；任意阶段出现不可恢复错误可进入 `FAILED`，已发布版本可创建 `ROLLBACK_REQUESTED` 工单。状态流转只能由指定角色和服务端规则触发。

| 状态 | 触发方 | 主产物 | Web 行为 | APP 行为 |
|---|---|---|---|---|
| `ASSET_INGESTED` | 网关/资产服务 | 点云资产、轨迹、坐标元数据 | 只读打开会话；可创建草稿 | 显示“待编辑” |
| `EDITING` | 地图工程师 | `MapRevision` 与操作日志 | 直接 3D 编辑和自动保存 | 显示编辑者、草稿号、保存时间 |
| `VALIDATING` | Web/服务端 | `ValidationRun` | 只读等待或查看流式问题 | 显示质量摘要，禁止审批 |
| `READY_FOR_APPROVAL` | 校验服务 | 候选地图包、哈希清单 | 只读审查 | 允许交付负责人审批 |
| `APPROVED` | APP | 已签名发布授权 | 只读查看 | 创建发布工单 |
| `DEPLOYING` | 发布代理 | 原子安装、Autoware 加载回执 | 只读查看 | 显示进度；允许授权回滚 |
| `DELIVERED` | 发布代理/机器人 | 验收报告、稳定地图包 | 只读复查 | 标记交付完成 |

```mermaid
stateDiagram-v2
  [*] --> ASSET_INGESTED
  ASSET_INGESTED --> EDITING: 创建草稿并获取编辑锁
  EDITING --> VALIDATING: 冻结草稿并提交校验
  VALIDATING --> EDITING: 有阻塞项，返回修复
  VALIDATING --> READY_FOR_APPROVAL: 校验和构建通过
  READY_FOR_APPROVAL --> APPROVED: APP交付负责人批准
  APPROVED --> DEPLOYING: 发布代理创建工单
  DEPLOYING --> DELIVERED: Autoware加载成功
  DEPLOYING --> ROLLBACK_REQUESTED: 加载失败/人工回滚
  ROLLBACK_REQUESTED --> DELIVERED: 回滚完成并生成回执
  EDITING --> FAILED: 资产/锁异常
  VALIDATING --> FAILED: 不可恢复构建异常
```

---

## 3. 目标架构与部署策略

![Web HD Map Studio 完整架构](./diagrams/web_hd_map_studio_full_architecture.png)

### 3.1 分层架构

| 层级 | 模块 | 职责 | 技术建议 |
|---|---|---|---|
| 工作站前端 | Studio Web | 三维场景、语义编辑、图层、属性、问题定位、会话状态 | React、TypeScript、Three.js、Potree 或等价点云层、TanStack Query、Zustand/Redux Toolkit。Potree 是适合大规模 WebGL 点云浏览的开源基础。[1] |
| API/BFF | Studio API | 认证、授权、会话、草稿、编辑锁、审计、聚合查询 | Spring Boot 3、Java 21、REST、WebSocket/STOMP 或原生 WebSocket |
| 空间与版本 | Map Domain Store | 项目、资产元数据、草稿、三维对象、关系、质量问题、审批记录 | PostgreSQL 16、PostGIS 3.x、Flyway |
| 点云资产 | Asset Service | PCD/LAS 原件上传、校验、分块、LOD 清单、预签名访问 | S3/MinIO、PDAL/转换 Worker、任务队列 |
| 构建与校验 | Lanelet2 Builder Worker | 草稿冻结、Lanelet2 生成、解析、规则执行、地图包构建 | 容器化 C++/Python Worker，封装 Lanelet2；由 API 通过队列或 Job API 调用 |
| 发布与回执 | Release Agent | 发布授权验证、原子安装、上一版本回滚、Autoware 加载确认 | 部署在边缘站/网关；mTLS 或签名校验 |
| 机器人运行域 | 协议网关、LIO-SAM、Autoware | 上传事实资产、接收已批准地图包、返回健康状态 | 与平台采用 HTTP/gRPC/MQTT 等受控协议；不暴露 ROS 2 图 |

### 3.2 最小部署拓扑

MVP 应优先部署到同一园区的边缘工控机：`studio-web`、`studio-api`、`postgres-postgis`、`minio`、`asset-worker` 和 `lanelet2-builder` 为独立容器；`release-agent` 靠近机器人网关。所有服务必须有明确健康检查、日志目录、配置文件和数据卷。浏览器通过局域网 HTTPS 访问 Studio；机器人通过受控网关进入资产上传和回执通道。

| 环境 | 目的 | 最小组成 | 数据要求 |
|---|---|---|---|
| 本地开发 | 前后端并行开发与单元测试 | Web、API、PostGIS、MinIO、Builder mock | 使用去标识化小点云切片与固定夹具 |
| 集成测试 | API、Builder、地图格式和质量门禁联调 | 完整容器编排、真实 Lanelet2 Worker | 固定园区测试点云和基线地图包 |
| 园区边缘 | 首批现场交付 | 完整组件、发布代理、机器人网关接口 | 真实点云资产与可恢复数据卷 |
| 中心化扩展 | 多园区项目管理 | 中心项目/版本库 + 园区边缘资产/发布代理 | 点云仍可本地留存，中心仅存索引与必要副本 |

### 3.3 安全边界

浏览器到 API 使用 HTTPS；事件通道使用认证后的 WSS；Worker、发布代理和机器人网关不接受浏览器直接调用。编辑锁、审批、发布和回滚都必须带操作者身份、时间、输入版本哈希和结果回执。JOSM/ASSURE 若在专家兜底流程中使用，只能通过受控导入/导出目录交换资产，不能绕过版本库、质量门禁和审批链。

---

## 4. 完整功能地图与版本范围

### 4.1 产品模块地图

| 模块 | MVP | V1.1–V1.5 | V2 规模化 |
|---|---|---|---|
| 项目与会话 | 单园区项目、会话列表、点云资产绑定 | 项目模板、复制会话、资产标签与检索 | 多园区、多机器人、跨项目资产复用 |
| 直接 3D 点云 | 分块加载、LOD、轨迹/关键帧、裁剪盒、点属性查看 | 历史点云差异、视图书签、点云质量热区 | 大规模多资产联合浏览、变更检测 |
| 语义编辑 | 通道、区域、任务点、充电/停靠点、设施线与基础关系 | 对象模板、批量属性、吸附规则、版本差异 | 多人协同、分支、审查批注、自动建议 |
| 校验 | 输入、几何、拓扑、业务、Lanelet2、Autoware 预加载 | 可配置规则集、规则豁免审批、质量趋势 | 多项目质量基线、自动回归、规则市场 |
| 版本与发布 | 单草稿、候选包、APP 审批、原子发布与回滚 | 差异审查、发布窗口、发布前试运行 | 批量车队发布、灰度、跨园区回滚编排 |
| 分析辅助 | 无 | 低风险对象建议、覆盖缺口提示 | 半自动通道提取、变更检测、人工复核闭环 |

### 4.2 MVP 语义对象

| 对象类别 | 对象 | 几何 | 必填属性 | 最低质量要求 |
|---|---|---|---|---|
| 通行域 | 巡逻通道 | 贴地 `LINESTRING Z` + 宽度 | `direction`、`widthMeters`、`speedLimitKph`、`enabled` | 最小长度、连续性、方向兼容、地面置信度 |
| 区域域 | 禁行区、限速区、减速区、电子围栏 | 贴地 `POLYGON Z` | `zoneType`、`speedLimitKph?`、`enabled` | 闭合、非自交、面积、与通道规则一致 |
| 任务域 | 巡更点、拍照点、门岗 | `POINT Z` + 航向 | `taskType`、`label`、`headingDeg` | 可达、关联通道、点位地面置信度 |
| 停靠域 | 充电点、停靠点 | `POINT Z` + 停靠范围 | `dockType`、`headingDeg`、`clearanceMeters` | 安全范围、可达性、方向限制 |
| 设施域 | 停止线、减速带、门禁线 | `LINESTRING Z` | `facilityType`、`riskLevel` | 与通道关系有效 |
| 关系域 | 连通、归属、规则、任务关联 | 图关系 | `relationType`、`fromId`、`toId` | 类型兼容、无孤立关键对象 |

---

## 5. 直接三维点云编辑器规格

### 5.1 宽屏工作台布局

| 区域 | 尺寸建议 | 内容 | 关键交互 |
|---|---:|---|---|
| 顶部会话栏 | 56–64px | 项目、会话 ID、点云版本、坐标基准、草稿版本、编辑锁、保存状态、提交校验 | 会话信息只读；仅草稿状态和提交动作可写 |
| 左侧资产/图层栏 | 280px | 点云、轨迹、关键帧、对象图层、问题、差异图层 | 显隐、过滤、按名称定位、锁定类别 |
| 中央直接 3D 画布 | 自适应 | 点云、轨迹、语义对象、问题锚点、裁剪盒、坐标轴和相机控件 | 环绕、平移、缩放、拾取、贴地绘制、对象编辑 |
| 右侧属性检查器 | 340px | 当前对象属性、关系、问题、历史操作、保存/删除 | 字段校验、关系绑定、删除确认、相机定位问题 |
| 底部状态条 | 32px | 工具、坐标、LOD、帧率、网络、草稿脏状态 | 纯状态呈现；断网时显示队列积压 |

### 5.2 相机与输入规范

| 操作 | 输入 | 行为 | 不变量 |
|---|---|---|---|
| 环绕 | 左键拖拽 | 围绕焦点旋转 | 非绘制状态下生效 |
| 平移 | 中键或 `Space + 左键` | 平移相机 | 不影响对象坐标 |
| 缩放 | 滚轮 | 改变相机距离 | 不穿透裁剪边界 |
| 聚焦对象 | 图层/问题点击、`F` | 飞行到包围盒 | 保持透视或正交相机类型 |
| 轨迹总览 | `R` | 聚焦轨迹与关键帧 | 只读快捷键 |
| 裁剪 | `C` 后操纵裁剪盒 | 只渲染局部点云 | 永不改写点云资产 |
| 复位 | `Home` | 回到会话默认视图 | 不构成草稿变更 |

默认使用透视相机和略俯视的园区尺度视角。允许临时切换到正交相机审查边界，但不得创建独立的二维地图模式；所有对象仍使用三维坐标与同一套射线拾取逻辑。

### 5.3 贴地编辑算法边界

1. 用户点击画布时，前端射线与当前加载点云块求交或读取局部表面采样结果。
2. 前端将候选点及其 `surfaceConfidence`、法线、局部密度提交给编辑状态机。
3. 当置信度低于阈值或无法稳定识别地面时，禁止落点并提示“无法可靠贴地”；不得虚构 Z 值。
4. 所有确认落点使用 `XYZ` 坐标保存；通道、区域、任务点和设施对象都绑定点云资产版本。
5. 专家模式可手动输入 Z，但必须生成审计事件，并在 `GEO-101` 中强制复核。

### 5.4 性能与降级策略

直接 3D 不等于整文件下载。原始 PCD/LAS 上传后在边缘站转换为层级细节分块和清单。前端依据视锥、距离、屏幕空间误差和设备能力请求点云块；网络或 GPU 压力变大时降低远景 LOD、刷新频率或点预算，但保留三维相机、轨迹和语义叠加。不得把降级策略替换为二维栅格。

| 层 | 职责 | 基本策略 |
|---|---|---|
| 资产 Worker | 转换、索引、切块 | 原始点云只读；输出可校验的 manifest 与块哈希 |
| API | 鉴权与 manifest 下发 | 按会话和点云版本生成短时访问权限 |
| 前端调度器 | 视锥裁剪、缓存、LOD | 维护最大点预算和请求优先级；淘汰不可见块 |
| 渲染器 | 点云、轨迹、对象、问题叠加 | 点云与语义对象必须共用本地坐标基准 |

---

## 6. 领域模型、存储模型与版本策略

### 6.1 核心实体关系

```mermaid
erDiagram
  MAP_PROJECT ||--o{ MAP_SESSION : owns
  MAP_SESSION ||--|| POINT_CLOUD_ASSET : locks
  MAP_SESSION ||--o{ MAP_REVISION : contains
  MAP_REVISION ||--o{ SEMANTIC_FEATURE : includes
  MAP_REVISION ||--o{ FEATURE_RELATION : includes
  MAP_REVISION ||--o{ EDIT_OPERATION : records
  MAP_REVISION ||--o{ VALIDATION_RUN : validates
  VALIDATION_RUN ||--o{ VALIDATION_ISSUE : produces
  MAP_REVISION ||--o{ MAP_PACKAGE : builds
  MAP_PACKAGE ||--o{ DEPLOYMENT_JOB : deploys
```

### 6.2 PostGIS 表设计建议

| 表 | 关键列 | 索引 / 约束 |
|---|---|---|
| `map_project` | `id`、`site_id`、`robot_model`、`srid`、`origin_json`、`status` | `site_id` 索引；生效项目坐标基准不可变 |
| `map_session` | `id`、`project_id`、`point_cloud_asset_id`、`status`、`created_by` | `(project_id, status)` 索引；状态机约束 |
| `point_cloud_asset` | `id`、`sha256`、`raw_uri`、`manifest_uri`、`transform_json`、`captured_at` | `sha256` 唯一；禁止 `UPDATE raw_uri` |
| `map_revision` | `id`、`session_id`、`base_revision_id`、`point_cloud_asset_id`、`etag`、`status`、`lock_owner`、`lock_expires_at` | 活动草稿锁唯一；绑定资产不可变 |
| `semantic_feature` | `id`、`revision_id`、`stable_key`、`kind`、`geometry`、`properties_jsonb`、`deleted_at` | `GIST(geometry)`；`(revision_id, stable_key)` 唯一 |
| `feature_relation` | `id`、`revision_id`、`relation_type`、`from_feature_id`、`to_feature_id` | 关系去重唯一索引 |
| `edit_operation` | `id`、`revision_id`、`operation_id`、`actor_id`、`payload_jsonb`、`created_at` | `operation_id` 全局唯一，确保幂等 |
| `validation_run` | `id`、`revision_id`、`revision_snapshot_hash`、`rule_set_version`、`status` | 冻结草稿哈希、规则版本必填 |
| `validation_issue` | `id`、`validation_run_id`、`rule_code`、`severity`、`feature_id`、`anchor_geometry`、`message` | `GIST(anchor_geometry)` 支持三维定位 |
| `map_package` | `id`、`revision_id`、`lanelet_sha256`、`manifest_jsonb`、`signature`、`status` | 只允许来自通过校验的版本 |
| `deployment_job` | `id`、`map_package_id`、`robot_id`、`status`、`rollback_package_id`、`receipt_jsonb` | 状态机与回滚源约束 |

### 6.3 TypeScript 领域类型基线

```ts
export type FeatureKind =
  | "PATROL_CHANNEL"
  | "NO_GO_ZONE"
  | "SPEED_ZONE"
  | "SLOW_ZONE"
  | "GEOFENCE"
  | "TASK_POINT"
  | "CHARGING_DOCK"
  | "PARKING_DOCK"
  | "FACILITY_LINE";

export type RevisionStatus =
  | "EDITING"
  | "VALIDATING"
  | "READY_FOR_APPROVAL"
  | "ARCHIVED";

export interface Point3D {
  x: number;
  y: number;
  z: number;
}

export interface SemanticFeature {
  id: string;
  stableKey: string;
  revisionId: string;
  kind: FeatureKind;
  geometry: GeoJsonGeometryWithZ;
  properties: Record<string, string | number | boolean | null>;
  surfaceConfidence: number;
  createdAt: string;
  updatedAt: string;
}

export interface RevisionOperation {
  operationId: string;
  revisionId: string;
  baseRevisionEtag: string;
  type: "feature.upsert" | "feature.delete" | "relation.upsert" | "relation.delete";
  actorId: string;
  occurredAt: string;
  payload: unknown;
}
```

### 6.4 版本不变量

1. `PointCloudAsset.sha256`、会话坐标基准、草稿绑定资产与候选地图包清单构成可追溯哈希链。
2. 前端不传完整草稿文件，只传可幂等的编辑操作批次；服务端以 `operationId` 去重、以 `ETag` 检测版本冲突。
3. 每次校验冻结一份草稿快照，`ValidationRun` 不能指向可变的工作副本。
4. 每个发布工单绑定唯一 `MapPackage` 和唯一回滚源；发布代理只能安装批准且签名有效的包。
5. 删除对象采用软删除并写入 `EditOperation`，确保差异审查和审计。

---

## 7. 服务接口、事件与权限契约

### 7.1 角色权限

| 能力 | `MAP_EDITOR` | `MAP_REVIEWER` | `DEPLOYMENT_MANAGER` | `ROBOT_GATEWAY` | `SYSTEM_WORKER` |
|---|---:|---:|---:|---:|---:|
| 读取会话、点云与草稿 | 是 | 是 | 是 | 受限 | 是 |
| 获取/续期编辑锁 | 是 | 否 | 否 | 否 | 否 |
| 编辑语义对象和关系 | 是 | 否 | 否 | 否 | 否 |
| 提交校验 | 是 | 是 | 否 | 否 | 是 |
| 查看质量详情 | 是 | 是 | 摘要 | 否 | 是 |
| 构建地图包 | 间接请求 | 间接请求 | 否 | 否 | 是 |
| 批准发布/回滚 | 否 | 否 | 是 | 否 | 否 |
| 上传点云资产与回执 | 否 | 否 | 否 | 是 | 是 |

### 7.2 REST API 基线

| 端点 | 方法 | 角色 | 说明 |
|---|---|---|---|
| `/api/v1/map-sessions/{id}` | `GET` | 全部授权角色 | 返回会话、资产、草稿、质量、包和发布摘要 |
| `/api/v1/map-sessions/{id}/revisions` | `POST` | `MAP_EDITOR` | 创建绑定会话点云资产的草稿并申请锁 |
| `/api/v1/revisions/{id}/lock` | `POST` / `DELETE` | `MAP_EDITOR` | 获取、续期、释放独占锁 |
| `/api/v1/revisions/{id}/point-cloud/manifest` | `GET` | `MAP_EDITOR`/`MAP_REVIEWER` | 返回分块、LOD、坐标、轨迹和关键帧清单 |
| `/api/v1/revisions/{id}/operations` | `POST` | `MAP_EDITOR` | 提交幂等操作批次；须含 ETag 和锁令牌 |
| `/api/v1/revisions/{id}/features` | `GET` | 读权限角色 | 分页加载对象和关系；返回 ETag |
| `/api/v1/revisions/{id}/validations` | `POST` | `MAP_EDITOR`/`MAP_REVIEWER` | 冻结草稿、触发校验任务 |
| `/api/v1/validation-runs/{id}` | `GET` | 读权限角色 | 返回分层结果、问题与三维锚点 |
| `/api/v1/map-packages/{id}` | `GET` | 读权限角色 | 返回哈希、清单、构建和审批状态 |
| `/api/v1/map-packages/{id}/approval` | `POST` | `DEPLOYMENT_MANAGER` | 审批并创建发布授权；APP 调用 |
| `/api/v1/deployment-jobs/{id}` | `GET` | 读权限角色 | 返回安装、Autoware 加载、回滚回执 |
| `/api/v1/gateway/assets` | `POST` | `ROBOT_GATEWAY` | 登记 PCD、轨迹、坐标元数据和哈希 |
| `/api/v1/gateway/deployment-receipts` | `POST` | `ROBOT_GATEWAY` | 回传原子安装与 Autoware 健康结果 |

### 7.3 编辑操作示例

```json
{
  "revisionId": "rev-park-a-003",
  "baseRevisionEtag": "W/\"a19c\"",
  "lockToken": "opaque-lock-token",
  "operations": [
    {
      "operationId": "f1ec0f43-a8ab-4b7f-82f9-d369df8be158",
      "type": "feature.upsert",
      "occurredAt": "2026-08-06T08:30:00Z",
      "payload": {
        "id": "channel-patrol-01",
        "stableKey": "park-a-patrol-east",
        "kind": "PATROL_CHANNEL",
        "geometry": {
          "type": "LineString",
          "coordinates": [[121.2, 56.8, 1.14], [125.9, 58.4, 1.18]]
        },
        "properties": {
          "direction": "BIDIRECTIONAL",
          "widthMeters": 2.4,
          "speedLimitKph": 8,
          "enabled": true
        },
        "surfaceConfidence": 0.94
      }
    }
  ]
}
```

### 7.4 事件模型

浏览器通过 `wss://{edge-host}/api/v1/revisions/{revisionId}/events` 订阅服务端事件。WebSocket 只用于状态推送，编辑事实仍以 REST 幂等写入为准。

| 事件 | 关键字段 | 前端动作 |
|---|---|---|
| `revision.lock_changed` | `ownerId`、`expiresAt` | 更新可编辑/只读状态 |
| `revision.saved` | `etag`、`savedAt` | 清空本地待提交队列，显示保存成功 |
| `validation.progress` | `runId`、`stage`、`progress` | 更新校验进度 |
| `validation.completed` | `runId`、`summary` | 加载问题列表与门禁结果 |
| `build.progress` | `packageId`、`stage` | 更新候选包构建状态 |
| `deployment.status` | `jobId`、`status`、`receipt` | Web 只读显示；APP 主动展示审批/发布状态 |

---

## 8. 质量门禁、构建、发布与回滚

### 8.1 服务端质量门禁

| 门禁层 | 规则示例 | 是否阻塞 | 失败处置 |
|---|---|---:|---|
| 输入一致性 | `INPUT-001`：点云哈希、坐标系、原点、机器人型号匹配 | 是 | 禁止编辑或构建；提示重新创建会话 |
| 三维几何 | `GEO-101`：贴地置信度、通道长度、区域闭合、自相交、超出覆盖范围 | 是/警告 | 相机定位锚点；禁止有阻塞项的审核 |
| 拓扑 | `TOPO-201`：通道端点连接、方向、孤立通道、任务点关联 | 是 | Web 修复后重检 |
| 业务安全 | `BIZ-301`：禁行冲突、限速范围、充电点停靠范围、巡更点可达 | 是 | 阻止构建或审批 |
| Lanelet2 构建 | `LL2-401`：XML、属性、关系、解析 | 是 | 不生成候选地图包 |
| Autoware 预加载 | `AW-501`：包完整性、加载、健康回执 | 是 | APP 禁止批准发布 |

只有当 `ValidationRun` 中不存在阻塞项、Lanelet2 Builder 成功、包哈希和资产哈希链完整，且 Autoware 预加载通过时，APP 才能激活“批准发布”。

### 8.2 构建与发布顺序

1. Web 提交草稿校验，API 固化 `revisionSnapshotHash`。
2. Builder Worker 从冻结草稿生成 Lanelet2 `.osm` 与地图包清单，并写入对象存储。
3. Validator Worker 对冻结快照运行规则，返回对象级问题与三维锚点。
4. 若无阻塞项，系统生成 `MapPackage`，计算 `laneletSha256`、`pointCloudSha256`、清单哈希和签名。
5. APP 读取质量摘要并由 `DEPLOYMENT_MANAGER` 创建审批记录。
6. Release Agent 验签、保留上一稳定包、原子写入候选包、触发 Autoware 加载检查。
7. 网关回传加载结果；成功则工单 `DELIVERED`，失败则自动恢复上一稳定包并记录回滚回执。

### 8.3 地图包清单基线

```json
{
  "schemaVersion": "1.0",
  "mapPackageId": "pkg-park-a-003",
  "projectId": "park-a",
  "revisionId": "rev-park-a-003",
  "pointCloudSha256": "...",
  "lanelet2Sha256": "...",
  "coordinateReference": {"srid": 0, "origin": [0, 0, 0]},
  "robotModel": "security-rover-v1",
  "autowareCompatibility": "validated-target-version",
  "validationRunId": "val-003",
  "validationRuleSetVersion": "2026.1",
  "approvedBy": "deployment-manager-id",
  "approvedAt": "2026-08-06T09:00:00Z",
  "signature": "base64-signature"
}
```

---

## 9. 工程结构与技术选型

### 9.1 推荐仓库结构

建议采用仓库级 Workspace，统一管理 OpenAPI、事件 schema、Fixture、Docker Compose 与基础文档。Spring Boot 与 Lanelet2 C++ Worker 可各自独立构建，但接口定义必须由共享 `contracts/` 目录驱动。

```text
hd-map-studio/
├── apps/
│   └── studio-web/                 # React + TS + Vite，直接3D编辑器
├── services/
│   ├── studio-api/                 # Spring Boot：会话、草稿、锁、审计、审批
│   ├── asset-worker/               # 点云哈希、分块、LOD manifest
│   ├── lanelet2-builder/           # 容器化C++/Python：Lanelet2构建与静态校验
│   └── release-agent/              # 边缘发布、回滚、网关回执适配
├── packages/
│   ├── contracts/                  # OpenAPI、JSON Schema、事件定义
│   ├── feature-model/              # 前端类型、枚举、几何校验与Fixture
│   └── ui-kit/                     # Studio通用布局和表单组件
├── infra/
│   ├── compose/                    # 本地/集成环境Docker Compose
│   ├── helm/                       # 后续可选：园区边缘K8s
│   └── db/                         # PostGIS初始化、Flyway迁移
├── docs/
│   ├── adr/                        # 架构决策记录
│   ├── fixtures/                   # 去标识化小型测试点云及地图基线
│   └── runbooks/                   # 点云导入、发布故障、回滚操作手册
└── scripts/                        # 合约生成、Fixture创建、集成测试入口
```

### 9.2 前端模块边界

| 前端模块 | 职责 | 禁止依赖 |
|---|---|---|
| `session-shell` | 会话加载、权限、保存状态、路由 | 不直接调用 WebGL API |
| `point-cloud-runtime` | manifest、块调度、缓存、LOD、射线拾取 | 不了解业务属性表单 |
| `scene-renderer` | 点云、轨迹、对象、问题标记渲染 | 不直接发起 HTTP 写操作 |
| `editor-tools` | 选择、通道、区域、任务点、设施、关系工具 | 不直接改数据库模型 |
| `feature-inspector` | 属性表单、关系、历史和删除确认 | 不直接操控相机状态 |
| `validation-panel` | 质量摘要、问题列表、定位跳转 | 不改校验结果 |
| `revision-store` | ETag、编辑锁、未提交操作、自动保存队列 | 不混入相机和渲染对象 |
| `api-client` | REST/WSS、序列化、错误处理 | 不保留 UI 状态 |

### 9.3 后端模块边界

| 模块 | 核心职责 | 必须测试 |
|---|---|---|
| `SessionModule` | 会话、项目、资产绑定、状态机 | 会话状态转移与无效状态拒绝 |
| `RevisionModule` | 草稿、锁、ETag、操作批次、审计 | 锁冲突、操作幂等、ETag 冲突 |
| `FeatureModule` | 三维对象、关系、对象查询 | 空间几何约束、软删除、关系完整性 |
| `ValidationModule` | 任务触发、问题记录、摘要聚合 | 阻塞项门禁、快照不可变、错误定位 |
| `PackageModule` | 构建状态、清单、哈希、签名 | 无校验包禁止构建、清单完整性 |
| `ApprovalModule` | APP 审批、授权、审计 | 非授权角色禁止审批 |
| `GatewayModule` | 资产登记、回执、协议鉴权 | 外部回执幂等、包签名验证 |

### 9.4 容器与运行时约束

`lanelet2-builder` 不与 Studio API 同进程。其容器按任务执行，将冻结草稿输入编译为输出包和校验产物。点云转换同样由 `asset-worker` 异步处理，不阻塞 API 请求。API 为事务和元数据服务；浏览器不承担原始点云转换、完整 Lanelet2 文件生成或机器人连接。

---

## 10. MVP 进度规划与验收

以下为按里程碑拆分的研发顺序，建议每个里程碑完成前都跑通集成测试、故障回退和演示用例。具体日历周期取决于团队人数与现有网关接口成熟度；请以“前置条件完成”而非简单日期判断是否进入下一阶段。

![Web HD Map Studio 研发路线图](./diagrams/web_hd_map_studio_roadmap.png)

| 里程碑 | 建议工作量 | 核心范围 | 交付物 | 退出条件 |
|---|---:|---|---|---|
| M0：项目与真实资产链路 | 2–3 周 | Workspace、边缘 Compose、会话、网关资产登记、点云哈希、分块 manifest、Web 只读三维浏览 | 可加载园区测试点云/轨迹的会话页 | 点云哈希、坐标基准、轨迹叠加一致；浏览器只读访问受控 |
| M1：单人直接3D编辑 | 3–4 周 | 编辑锁、操作协议、通道/区域/任务点/停靠点、贴地落点、自动保存、对象属性 | 可创建、保存、重新打开草稿的三维编辑工作台 | 完整对象链可在同一点云版本复现；锁冲突和断网待提交可处理 |
| M2：质量与Lanelet2闭环 | 3–4 周 | 校验 Worker、对象级问题、相机定位、Lanelet2 构建、候选包、质量摘要 | 修复—复检—构建的闭环 | 人为注入的断连、禁行冲突、坐标错误均能被阻断并定位 |
| M3：APP审批与机器人交付 | 2–3 周 | APP 读摘要、审批授权、发布代理、Autoware 加载回执、回滚 | 首个园区交付报告 | 成功加载可交付；失败自动回滚并有可读回执 |

### 10.1 M0 任务拆分

| 工作包 | 任务 | 验收 |
|---|---|---|
| 运行环境 | Compose：PostGIS、MinIO、API、Web、Worker stub | 一条命令启动；健康检查通过 |
| 合约先行 | OpenAPI、事件 JSON Schema、TypeScript 与 Java 代码生成 | Web/API 共享类型不手写复制 |
| 会话接入 | 网关资产登记、哈希、坐标系、会话读取 | 不完整资产被拒绝 |
| 点云只读 | manifest、预签名块访问、三维场景、轨迹叠加 | 同一会话可重复打开且坐标不漂移 |
| 安全基线 | 角色、JWT/会话、审计中间件 | 无令牌或错误角色不能获取资产 |

### 10.2 M1 任务拆分

| 工作包 | 任务 | 验收 |
|---|---|---|
| 草稿锁 | 获取、续期、过期、只读降级 | 双窗口竞争仅一方能写 |
| 三维拾取 | 点云射线、地面置信度、贴地锚点 | 低置信度区域不能静默落点 |
| 对象工具 | 通道、区域、任务点、停靠点、设施与关系 | 属性和几何完整保存、重载一致 |
| 保存与冲突 | 5 秒节流、手动保存、ETag 冲突 | 重试幂等，无静默覆盖 |
| 编辑体验 | 图层、属性检查器、快捷键、撤销/重做（仅当前本地操作） | 一线工程师可独立完成一个小园区草稿 |

### 10.3 M2/M3 任务拆分

| 工作包 | M2 任务 | M3 任务 |
|---|---|---|
| 质量门禁 | 输入、几何、拓扑、业务规则，问题三维锚点 | 将“全绿”摘要提供给 APP |
| Builder | 冻结草稿、Lanelet2 导出、解析、包清单 | 包签名与版本清单进入审批授权 |
| APP 协作 | Web 只读显示质量/包状态 | APP 触发审批、发布、回滚 |
| 网关与Autoware | Builder 使用适配器模拟加载回执 | 真实原子安装、Autoware 加载检查、回滚演练 |

### 10.4 MVP 首个园区验收剧本

选取含道路转角、门岗、充电点、禁行区和减速区域的园区。工程师用 LIO-SAM 完成建图，APP 创建会话；Web 使用直接三维点云绘制两条相连巡逻通道、一个禁行区、一个限速区、三个巡更点和一个充电点；系统应至少发现并三维定位一个刻意注入的通道断连问题；修复后通过质量门禁，Builder 生成包；APP 批准发布；机器人成功加载 Autoware 地图；再执行一次故意失败后的自动回滚演练。该剧本必须覆盖资产绑定、编辑、校验、构建、审批、加载和恢复性。

---

## 11. MVP 后版本规划

| 版本 | 目标 | 新增能力 | 进入条件 |
|---|---|---|---|
| V1.1：质量产品化 | 降低常规项目对专家的依赖 | 规则集配置、豁免审批、质量趋势、差异审查、对象模板、错误一键修复辅助 | M3 已在至少一个园区稳定运行 |
| V1.2：交付效率 | 支撑同类园区复制 | 项目模板、地图复用、批量属性、资产检索、发布窗口与试运行包 | 常规园区可由实施工程师独立完成 |
| V1.5：协作与审查 | 多人并行而不损失可追溯性 | 评论、审查任务、分支、合并策略、远程审查、变更通知 | 单草稿流出现明确瓶颈且版本体系稳定 |
| V2：规模化运营 | 多园区、多机器人持续维护 | 车队灰度发布、中心索引、边缘同步、跨园区指标 | 多园区并行交付成为常态 |
| V2.5：智能辅助 | 降低重复勾绘成本 | 通道建议、区域建议、变更检测、人工确认队列 | 所有 AI 输出仍必须通过同一质量门禁 |

ASSURE/JOSM 在 V1 前可作为历史资产导入、复杂 Lanelet2 关系复核和异常兜底工具；但一线正常流程中不暴露为主工作台，以免桌面工具的自由操作破坏版本和审批纪律。

---

## 12. 测试、安全与运维要求

### 12.1 测试金字塔

| 层级 | 范围 | 示例 |
|---|---|---|
| 单元测试 | 几何辅助函数、状态机、ETag、锁、规则函数 | 自交区域、断连通道、重复操作、锁过期 |
| 组件测试 | 编辑工具、属性表单、问题定位、保存队列 | 低置信度落点阻断、删除确认、问题高亮 |
| API 集成测试 | PostGIS、权限、编辑操作、校验 Job、Builder adapter | 非法角色、版本冲突、快照不可变、门禁阻断 |
| Worker 合约测试 | 草稿输入、Lanelet2 输出、问题 schema | 固定夹具产出可解析 `.osm` |
| 端到端测试 | M0–M3 验收剧本 | 资产→编辑→修复→发布→回滚 |
| 现场演练 | 实际网关与 Autoware | 网络抖动、机器人重启、发布中断、回滚恢复 |

### 12.2 必须覆盖的异常场景

1. 点云哈希与会话不一致。
2. 坐标原点缺失或与草稿不一致。
3. 编辑锁被另一用户占用、续期失败或过期。
4. 编辑操作在断网后重放、重复提交或 ETag 冲突。
5. 点云低密度区域无法可靠贴地。
6. 区域自交、通道断连、方向矛盾、任务点不可达、禁行冲突。
7. Lanelet2 构建失败或 Autoware 加载失败。
8. 发布中断、回执超时、需要自动回滚至上一稳定版本。

### 12.3 安全与审计

所有资产 URI 应为短时、会话级授权访问；编辑锁令牌不能写入浏览器持久存储；审批和发布事件必须记录身份、角色、资产/包哈希、时间、原因和回执。发布代理应验证审批授权、包签名、目标机器人和回滚源，不接受浏览器传来的任意文件路径或地图内容。

### 12.4 可观测性

每个请求和异步任务必须携带 `traceId`、`mapSessionId`、`revisionId`、`validationRunId` 或 `deploymentJobId`。仪表盘至少观察资产导入耗时、点云分块成功率、草稿保存冲突率、校验耗时、阻塞规则分布、Builder 成功率、发布成功率、加载失败率和回滚次数。日志不得输出完整点云内容、认证令牌或审批签名。

---

## 13. Claude Code 实施指令

### 13.1 使用方式

将本文件与以下已存在的文档一并放入目标仓库的 `docs/`：

1. `Web_HD_Map_Studio_MVP规划.md`
2. `Web_HD_Map_Studio_MVP_直接3D编辑器规格.md`
3. `Web_HD_Map_Studio_MVP_工程与接口规格.md`
4. `diagrams/web_hd_map_studio_full_architecture.png`

Claude Code 必须先阅读这些文档，再开始生成代码。开发过程遵循 **M0 → M1 → M2 → M3**，不允许一次性生成所有后续版本功能。

### 13.2 可直接复制的主提示词

```text
你正在实现 Web HD Map Studio，服务于园区轮式保安机器人交付。

先阅读 docs/Web_HD_Map_Studio_完整方案与Claude_Code实施蓝图.md 及所有链接的MVP规格文档。严格遵守以下约束：
1. Web 是工作站浏览器中的专业地图生产工具；Android APP 负责审批、发布和回滚。Web 不得实现发布按钮、机器人控制或 ROS 2 DDS 连接。
2. 编辑器必须是直接 3D 点云模式。不要创建 2D 栅格、俯视地图或二维编辑页面。正交相机仅是三维场景的一种相机参数。
3. 点云是只读、不可变资产。所有草稿、对象、校验和地图包都必须绑定 pointCloudAssetId、哈希和坐标基准。
4. 浏览器只提交幂等编辑操作和读取结果；服务端才是唯一生成 Lanelet2 `.osm`、运行质量校验和创建地图包的地方。
5. 实现单草稿独占编辑锁、ETag 冲突检测、5秒节流自动保存和断网待提交队列。不要在MVP实现CRDT或多人协同。
6. 先实现M0。每个里程碑都必须有单元测试、API集成测试和一个可演示的端到端夹具场景；所有测试通过后再进入下一个里程碑。
7. 使用TypeScript严格模式；所有API、事件、领域枚举和错误代码由共享contracts定义；不要在前端和后端手写重复类型。
8. 任何阻塞性质量结论都只能由服务端Worker生成。前端可以定位问题、显示问题和提交复检，但不能修改“通过/失败”。
9. 发布代理和Lanelet2 Builder须与业务API分进程/容器。先实现接口适配器和fixture，再接入真实网关与Lanelet2运行时。
10. 完成每个任务后更新 docs/implementation-status.md、测试结果和README中的启动方式。遇到未定义的机器人网关协议时，创建明确的接口适配器和TODO，不要猜测协议。

当前任务：仅实现 M0：工程Workspace、容器编排、共享contracts、会话与点云资产登记、分块manifest API、Web只读直接3D点云/轨迹浏览、身份权限基线、测试夹具与端到端演示。不得提前实现编辑、质量门禁、发布或AI能力。
```

### 13.3 Claude Code 的增量任务清单

| 顺序 | Claude Code 任务 | 完成证据 |
|---:|---|---|
| 1 | 初始化仓库结构、格式化、Lint、测试、Compose、环境示例 | `README` 与一条启动命令 |
| 2 | 写 `contracts`：OpenAPI、事件 schema、错误码、领域枚举 | 前后端代码生成或共享类型测试 |
| 3 | 实现 PostGIS 迁移和 Session/Asset API | 集成测试证明资产绑定不可变 |
| 4 | 实现 `asset-worker` manifest stub 和受控块访问 | Web 能读取 fixture manifest |
| 5 | 实现 Web 会话页和只读 3D 点云/轨迹 | 截图 + e2e 测试 |
| 6 | 实现编辑锁、草稿、操作协议和自动保存 | 双用户锁冲突和重复操作测试 |
| 7 | 实现 M1 编辑工具与对象属性面板 | fixture 草稿可保存、重开、修改 |
| 8 | 实现 Validator/Builder adapter、问题定位和候选包 | 注入错误可阻断，修复后可构建 |
| 9 | 接入 APP 审批、网关回执、发布代理和回滚 | 端到端交付和回滚演练 |
| 10 | 为真实 Lanelet2、点云处理与网关协议替换适配器 | 真实园区集成测试报告 |

### 13.4 代码质量硬性要求

| 类别 | 要求 |
|---|---|
| 前端 | 不把 WebGL 对象放入全局业务 Store；渲染器、编辑器、API 与 UI 状态分层；所有异步保存可取消/重试。 |
| 后端 | 业务事务不执行大点云转换或 Lanelet2 构建；长任务必须异步、可查询、可重试。 |
| 数据 | 使用迁移；三维几何使用带 SRID 的 PostGIS 类型；每张审计关键表保留创建者和时间。 |
| 安全 | 不在前端保存网关密钥；所有包、审批与回执带版本和哈希；资产下载仅经授权。 |
| 测试 | 每个状态机转移、权限边界、质量阻断和回滚路径必须自动化覆盖。 |
| 文档 | API 变更先更新 OpenAPI/Schema；每个里程碑更新实现状态与运行手册。 |

---

## 参考资料

[1]: https://github.com/potree/potree "Potree：开源 WebGL 大规模点云浏览器"

[2]: https://github.com/fzi-forschungszentrum-informatik/Lanelet2 "Lanelet2：自动驾驶高清地图处理框架"

[3]: https://autowarefoundation.github.io/autoware-documentation/main/how-to-guides/integrating-autoware/creating-maps/creating-vector-map/ "Autoware：创建矢量地图指南"

[4]: https://docs.ros.org/en/rolling/Developer-Tools/Introspection-and-analysis/Security/Introducing-ros2-security.html "ROS 2 安全通信概述"
