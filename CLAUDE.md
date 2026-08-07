# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 仓库现状

本仓库目前**只有规划文档，尚无任何代码**。没有 `package.json`、构建脚本、测试框架或源代码目录——这些都需要从零搭建。在开始写任何代码之前，必须先完整阅读以下文档：

1. `Web_HD_Map_Studio_完整方案与Claude_Code实施蓝图.md` —— 唯一权威的总体方案，含产品边界、架构、数据模型、API 契约、质量门禁和分期实施指令（第 13 节是专门写给 Claude Code 的执行提示词和任务清单）。
2. `docs/Web_HD_Map_Studio_MVP规划.md` —— MVP 范围与用户角色的精简版（内容是蓝图第 1–2 节的摘要）。
3. `docs/Web_HD_Map_Studio_MVP_直接3D编辑器规格.md` —— 3D 编辑器 UI/交互规格细节。
4. `docs/Web_HD_Map_Studio_MVP_工程与接口规格.md` —— 工程架构与 API 契约的精简版。
5. `docs/diagrams/web_hd_map_studio_full_architecture.mmd` —— 架构 Mermaid 图源文件。

四份 `docs/` 文档基本是主蓝图对应章节的摘要，如有细节冲突，以主蓝图（仓库根目录）为准。

## 产品是什么

Web HD Map Studio 是运行在实施笔记本/边缘工控机浏览器中的**专业高清语义地图生产工作台**，服务于园区轮式保安机器人。它把 LIO-SAM 产生的三维点云、轨迹和坐标基准，转化为可审计的园区语义地图草稿，并由服务端构建为 Lanelet2 地图包，最终交付给 Autoware。

**一句话边界：Web 只写地图草稿，Android 实施部署 APP 只决定能否交付，机器人端只接受已批准的地图包。**

## 已冻结的架构决策（不可违反）

这些约束在蓝图第 1.2 节被明确"冻结"，实现任何功能前必须先确认没有违反：

- **主编辑模式是直接 3D 点云工作流**——禁止实现 2D 栅格或俯视编辑页；正交相机只是同一 3D 场景的一种相机参数，不是独立的二维模式。
- **点云是只读、不可变事实资产**——只能新建点云版本；任何草稿、语义对象、校验和地图包都必须绑定 `pointCloudAssetId`、SHA256 哈希和坐标基准。
- **最终交付格式是 Lanelet2 `.osm` + 已签名地图包清单**——浏览器内部编辑协议和 GeoJSON 只用于前后端交互，绝不能成为发布事实标准。Lanelet2 `.osm` 只能由服务端 Worker 生成，浏览器不得在前端拼装或编辑 Lanelet2 XML。
- **发布权仅属于实施部署 APP / 交付审批端**——Web 没有发布按钮，不能触发发布或回滚，也不能直连机器人或 ROS 1 计算图(master/topics)。
- **MVP 阶段是单草稿独占编辑锁**——不实现 CRDT、实时协同或分支合并。
- **所有阻塞性质量结论只能由服务端 Worker 生成**——前端可以定位、展示问题、发起复检，但不能修改"通过/失败"判定。

## 里程碑顺序（必须严格递增，不可跳跃）

开发严格按 **M0 → M1 → M2 → M3** 推进，每个里程碑完成前必须跑通对应集成测试和端到端演示夹具，不允许一次性实现后续里程碑的功能。

| 里程碑 | 范围 | 退出条件 |
|---|---|---|
| M0 | Workspace、边缘 Compose、共享 contracts、会话与点云资产登记、分块 manifest API、Web 只读 3D 点云/轨迹浏览、身份权限基线 | 点云哈希、坐标基准、轨迹叠加一致；无令牌/错误角色无法获取资产 |
| M1 | 单人直接 3D 编辑：编辑锁、幂等操作协议、通道/区域/任务点/停靠点工具、贴地落点、5 秒节流自动保存、ETag 冲突检测 | 完整对象链可在同一点云版本复现；锁冲突和断网待提交队列可正确处理 |
| M2 | 质量与 Lanelet2 闭环：校验 Worker、对象级问题三维定位、Lanelet2 构建、候选包、质量摘要 | 人为注入的通道断连/禁行冲突/坐标错误均能被阻断并精确定位 |
| M3 | APP 审批与机器人交付：APP 读摘要、审批授权、发布代理、Autoware 加载回执、自动回滚 | 成功加载可交付；失败能自动回滚并生成可读回执 |

当前若无相反说明，默认正在实现 **M0**：仅搭建工程 Workspace、容器编排、共享 contracts、会话/点云资产登记、分块 manifest API、Web 只读 3D 浏览、身份权限基线、测试夹具和端到端演示——不得提前实现编辑、质量门禁、发布或 AI 能力。

## 建议的仓库结构（尚待创建）

蓝图第 9.1 节给出的目标结构：

```text
apps/
  studio-web/          # React + TypeScript + Vite + Three.js/Potree，直接 3D 编辑器
services/
  studio-api/           # Spring Boot 3 / Java 21：会话、草稿、锁、审计、审批
  asset-worker/          # 点云哈希、分块、LOD manifest
  lanelet2-builder/      # 容器化 C++/Python：Lanelet2 构建与静态校验（独立容器，非同进程）
  release-agent/         # 边缘发布、回滚、网关回执适配
packages/
  contracts/             # OpenAPI、JSON Schema、事件定义（前后端共享类型的唯一来源）
  feature-model/         # 前端类型、枚举、几何校验与 Fixture
  ui-kit/                # Studio 通用布局和表单组件
infra/
  compose/               # 本地/集成环境 Docker Compose
  helm/                  # 后续可选：园区边缘 K8s
  db/                    # PostGIS 初始化、Flyway 迁移
docs/
  adr/                   # 架构决策记录
  fixtures/              # 去标识化小型测试点云及地图基线
  runbooks/               # 点云导入、发布故障、回滚操作手册
scripts/                 # 合约生成、Fixture 创建、集成测试入口
```

**合约先行**：`packages/contracts/` 驱动前后端代码生成，禁止在 `apps/studio-web` 和 `services/studio-api` 中手写重复的类型定义。

## 技术选型基线

| 层 | 技术 |
|---|---|
| 前端 | React、TypeScript（严格模式）、Three.js、Potree（或等价点云渲染层）、TanStack Query、Zustand/Redux Toolkit |
| API/BFF | Spring Boot 3、Java 21、REST、WebSocket/STOMP 或原生 WebSocket |
| 空间与版本库 | PostgreSQL 16、PostGIS 3.x、Flyway 迁移 |
| 点云资产 | S3/MinIO、PDAL/转换 Worker、任务队列 |
| 构建与校验 | 容器化 C++/Python Worker 封装 Lanelet2，通过队列或 Job API 被 API 调用 |
| 发布回执 | 边缘 Release Agent，mTLS 或签名校验 |

## 前端模块边界（禁止跨层依赖）

| 模块 | 职责 | 禁止依赖 |
|---|---|---|
| `session-shell` | 会话加载、权限、保存状态、路由 | 不直接调用 WebGL API |
| `point-cloud-runtime` | manifest、块调度、缓存、LOD、射线拾取 | 不了解业务属性表单 |
| `scene-renderer` | 点云、轨迹、对象、问题标记渲染 | 不直接发起 HTTP 写操作 |
| `editor-tools` | 选择、通道、区域、任务点、设施、关系工具 | 不直接改数据库模型 |
| `feature-inspector` | 属性表单、关系、历史和删除确认 | 不直接操控相机状态 |
| `validation-panel` | 质量摘要、问题列表、定位跳转 | 不改校验结果 |
| `revision-store` | ETag、编辑锁、未提交操作、自动保存队列 | 不混入相机和渲染对象 |
| `api-client` | REST/WSS、序列化、错误处理 | 不保留 UI 状态 |

## 后端模块边界

| 模块 | 核心职责 | 必须测试 |
|---|---|---|
| `SessionModule` | 会话、项目、资产绑定、状态机 | 会话状态转移与无效状态拒绝 |
| `RevisionModule` | 草稿、锁、ETag、操作批次、审计 | 锁冲突、操作幂等、ETag 冲突 |
| `FeatureModule` | 三维对象、关系、对象查询 | 空间几何约束、软删除、关系完整性 |
| `ValidationModule` | 任务触发、问题记录、摘要聚合 | 阻塞项门禁、快照不可变、错误定位 |
| `PackageModule` | 构建状态、清单、哈希、签名 | 无校验包禁止构建、清单完整性 |
| `ApprovalModule` | APP 审批、授权、审计 | 非授权角色禁止审批 |
| `GatewayModule` | 资产登记、回执、协议鉴权 | 外部回执幂等、包签名验证 |

`lanelet2-builder` 和 `release-agent` 必须与 `studio-api` 分进程/分容器运行；点云转换由 `asset-worker` 异步处理，不能阻塞 API 请求事务。

## 核心不变量（写代码时必须保持）

1. `PointCloudAsset.sha256`、会话坐标基准、草稿绑定资产与候选地图包清单构成可追溯哈希链，任何一环缺失都应视为错误。
2. 前端不传完整草稿文件，只传带 `operationId` 的幂等编辑操作批次；服务端以 `operationId` 去重、以 `ETag` 检测版本冲突，冲突时返回错误而非静默覆盖。
3. 每次校验冻结一份草稿快照（`revisionSnapshotHash`），`ValidationRun` 绝不能指向可变的工作副本。
4. 每个发布工单绑定唯一 `MapPackage` 和唯一回滚源。
5. 删除对象采用软删除（写 `deleted_at`）并记录 `EditOperation`，保证差异审查和审计可追溯。
6. 贴地编辑：当地面置信度（`surfaceConfidence`）低于阈值时禁止落点，不得虚构 Z 值。

## 测试要求

蓝图第 12.1 节要求覆盖以下测试金字塔层级，且每个状态机转移、权限边界、质量阻断和回滚路径都必须自动化覆盖：

- 单元测试：几何辅助函数、状态机、ETag、锁、规则函数
- 组件测试：编辑工具、属性表单、问题定位、保存队列
- API 集成测试：PostGIS、权限、编辑操作、校验 Job、Builder adapter
- Worker 合约测试：草稿输入、Lanelet2 输出、问题 schema（固定夹具产出可解析的 `.osm`）
- 端到端测试：对应各里程碑的验收剧本（资产 → 编辑 → 修复 → 发布 → 回滚）

必须覆盖的异常场景见蓝图第 12.2 节（点云哈希不一致、坐标原点缺失、编辑锁冲突/过期、断网重放、低密度区域贴地失败、区域自交/通道断连、Lanelet2/Autoware 构建加载失败、发布中断需自动回滚等）。

## 安全与审计要求

- 所有资产 URI 必须是短时、会话级授权访问；编辑锁令牌不得写入浏览器持久存储。
- 审批和发布事件必须记录身份、角色、资产/包哈希、时间、原因和回执。
- 发布代理只信任服务端生成的已签名包，不接受浏览器传来的任意文件路径或地图内容。
- 每个请求和异步任务必须携带 `traceId`、`mapSessionId`、`revisionId`、`validationRunId` 或 `deploymentJobId`。
- 日志不得输出完整点云内容、认证令牌或审批签名。

## 完成任务后

按蓝图第 13.4 节要求：每个里程碑完成后需更新 `docs/implementation-status.md`（尚待创建）、测试结果，以及 README 中的启动方式。遇到未定义的机器人网关协议时，创建明确的接口适配器和 TODO，不要猜测协议。
