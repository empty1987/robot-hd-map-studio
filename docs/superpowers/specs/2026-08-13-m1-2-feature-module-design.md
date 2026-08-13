# M1-2: 语义对象后端(FeatureModule) 设计规格

## 目标

实现 `FeatureModule`:蓝图 4.2 节五类语义对象(通道/区域/任务点/停靠点/设施)与关系(连通/归属/规则/任务关联)的存储、结构性校验、软删除、查询。M1-2 完成后,客户端应该能把一批异质编辑操作(新建通道 + 移动任务点 + 删除区域)原子提交,服务端结构性校验通过后落库,查询接口能读回完整、一致的对象状态。

## 架构

### 模块边界

`FeatureModule`(Java 包 `com.hdmapstudio.studioapi.feature`)只做两件事:结构性校验、把校验通过的操作落成 `semantic_feature`/`feature_relation` 表的当前状态。**不做**任何跨对象的空间/拓扑质量校验(自交、断连、方向兼容、地面置信度、最小长度等)——那是蓝图 GEO-101/TOPO-201 规则,属于 M2 `ValidationModule` 的职责,需要跨对象空间计算能力,M1-2 阶段不引入。

### 与 RevisionModule 的协作

M1-1 已经把 `RevisionModule`(草稿/锁/幂等操作批次/ETag)落地并合并,设计上刻意保证"`RevisionModule` 只管操作日志,不解释语义"。M1-2 **不修改 `RevisionModule` 任何代码**,而是新增 `FeatureController` 提供独立端点 `POST /api/v1/map-revisions/{revisionId}/feature-operations`:

1. 一个 `@Transactional` 的 `FeatureService` 方法,先调用已合并的 `RevisionService.submitOperations(revisionId, lockToken, expectedVersion, actorSubject, operations)` 完成锁校验、版本校验、写 `edit_operation` 审计日志(这一步失败——`LOCK_CONFLICT`/`REVISION_CONFLICT`——直接抛异常,事务回滚,不产生任何 `semantic_feature`/`feature_relation` 写入)。
2. 成功后,在**同一个事务**里把提交批次里每条操作的 `payload` 解析、结构性校验、写入 `semantic_feature`/`feature_relation`。

两步写入(RevisionModule 的日志 + FeatureModule 的当前状态表)靠同一个 Spring 事务保证原子性,不需要跨模块协调机制。

### 点云版本绑定

`semantic_feature` 不冗余存储 `pointCloudAssetId`。哈希链通过 `semantic_feature.revision_id → map_revision.session_id → map_session.point_cloud_asset_id` 这条既有链路追溯,与蓝图核心不变量 #1(点云资产哈希链可追溯)保持一致,不引入冗余、可能与源头不同步的字段。

### 幂等性

`RevisionModule.submitOperations` 只返回 `{version, appliedCount}`,不暴露"这批里具体哪些 `operationId` 是新写入的、哪些是重放去重跳过的"。M1-2 通过**客户端生成对象主键**规避对这份信息的依赖:创建操作的 `payload` 携带客户端生成的 `featureId`/`relationId`(与 `operationId` 同一套 UUID-by-client 思路),`semantic_feature.id`/`feature_relation.id` 直接取这个值。

`UPDATE_FEATURE`(整体覆盖式更新 `geometry`/`properties`)与 `DELETE_FEATURE`(仅当 `deleted_at` 当前为空时才写入,重复应用不改变已记录的删除时间)本身对重复应用是幂等的——不需要额外判定,重复设置为同一目标状态结果不变。

**`CREATE_FEATURE`/`CREATE_RELATION` 需要专门区分"真重试"与"ID 冲突",不能简单"已存在就跳过"。** 若只按主键判空跳过,会把两种性质完全不同的情况混为一谈:

- 真·网络重试:同一个 `operationId` 带着同一个 `featureId` 再次提交 → 应当静默成功(与 RevisionModule 对纯重试批次的处理语义一致)。
- 客户端 bug:一个全新的 `operationId` 却复用了另一次创建已经占用的 `featureId` → 如果也静默跳过,就是"响应显示成功但请求携带的这次创建其实从未发生"的静默失败——这正是 M1-1 最终审查 I3 发现并修复过的那类问题,M1-2 不能重蹈覆辙。

为此 `semantic_feature`/`feature_relation` 各带一列 `created_by_operation_id`(见下方数据模型),只用于创建操作的这一判定:
- `featureId`/`relationId` 不存在 → 正常创建,`created_by_operation_id` 记为本次 `operationId`。
- `featureId`/`relationId` 已存在且 `created_by_operation_id` 等于本次 `operationId` → 判定为真重试,视为已应用,静默返回成功(不重复写入)。
- `featureId`/`relationId` 已存在但 `created_by_operation_id` 不等于本次 `operationId` → 判定为 ID 冲突,整批以 `FEATURE_CONFLICT`(409)拒绝,零写入。

### 审计

`edit_operation`(M1-1 已有,含 `actor_subject`)是唯一的审计轨迹,记录"谁在什么时候改了什么"。`semantic_feature`/`feature_relation` 是当前状态的物化视图,不重复存储 `actor_subject`——避免审计信息出现两处可能不同步的副本。

## 技术栈

延续 M0/M1-1 基线:Spring Boot 3 / Java 21、PostgreSQL 16(Spring Data JDBC,非 JPA)、Flyway、JWT 鉴权。

**几何存储**:GeoJSON 文本存 `TEXT` 列,不引入 PostGIS `geometry` 类型列或 JTS 几何库依赖——与 M1-1 `edit_operation.payload` 用 `TEXT` 而非 `JSONB` 同一思路(避免为还用不上的能力引入自定义 Spring Data JDBC 类型转换器)。M1-2 不需要真正的空间查询(`ST_Intersects` 等),那是 M2 `ValidationModule` 的需求,届时再引入 PostGIS 列(新增列 + 回填,不是难事)。

## 全局约束

1. `FeatureModule` 绝不做跨对象空间/拓扑质量校验;只做结构性完整性校验(必填属性齐全、几何形状合法、引用的对象/关系端点存在且未软删除)。
2. `FeatureModule` 绝不直接访问 `MapRevisionRepository`/`EditOperationRepository`;只通过 `RevisionService` 的四个公开方法(`acquireOrRenewLock`/`releaseLock`/`submitOperations`/`getRevisionOrThrow`)与 `RevisionModule` 交互,不修改其任何代码。
3. `semantic_feature.id`/`feature_relation.id` 由客户端在 `payload` 中提供(不由数据库生成),据此实现幂等写入。
4. 软删除:`DELETE_FEATURE`/`DELETE_RELATION` 写 `deleted_at`,不做物理删除;所有查询默认过滤 `deleted_at IS NOT NULL` 的记录。
5. 每条编辑操作在同一个数据库事务里完成"RevisionModule 日志写入 + FeatureModule 状态写入",不允许出现只有一侧成功的中间态。
6. 几何存 GeoJSON `TEXT`,不引入 PostGIS geometry 列/JTS 依赖。
7. 先扩展 contracts,再实现后端(既有模式)。

## 数据模型

```sql
-- V3__feature_module.sql

-- semantic_feature:单表多态,覆盖蓝图 4.2 五类语义对象(通道/区域/任务点/停靠点/设施)。
-- feature_type 是一级判别列;每类对象内部的具体子类型(如 zoneType=禁行区/限速区)
-- 放在 properties JSON 里,不再拆分二级判别列——避免为"以后可能增加的子类型"
-- 预先设计过多结构,子类型枚举值的增减只影响 Java 校验器,不动 schema。
CREATE TABLE semantic_feature (
    id UUID PRIMARY KEY,                    -- 客户端生成(创建操作的 featureId)
    revision_id UUID NOT NULL REFERENCES map_revision(id),
    feature_type TEXT NOT NULL,             -- CHANNEL / ZONE / WAYPOINT / DOCK / FACILITY
    geometry TEXT NOT NULL,                 -- GeoJSON Geometry(LineString/Polygon/Point,坐标含 Z)
    properties TEXT NOT NULL,               -- 自由格式 JSON,按 feature_type 有不同必填键
    -- 创建该行的 operationId,仅用于区分 CREATE_FEATURE 的"真重试"与"ID 冲突"
    -- (见上方"幂等性"一节),不作为通用审计字段——完整审计轨迹在 edit_operation。
    created_by_operation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ                  -- 软删除标记,NULL 表示存活
);
CREATE INDEX idx_semantic_feature_revision_alive
    ON semantic_feature(revision_id) WHERE deleted_at IS NULL;

-- feature_relation:关系域(连通/归属/规则/任务关联)。
CREATE TABLE feature_relation (
    id UUID PRIMARY KEY,                    -- 客户端生成(relationId)
    revision_id UUID NOT NULL REFERENCES map_revision(id),
    relation_type TEXT NOT NULL,            -- CONNECTS / BELONGS_TO / APPLIES_RULE / ASSOCIATED_TASK
    from_feature_id UUID NOT NULL REFERENCES semantic_feature(id),
    to_feature_id UUID NOT NULL REFERENCES semantic_feature(id),
    created_by_operation_id UUID NOT NULL,  -- 同上,仅用于 CREATE_RELATION 的重试/冲突判定
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);
CREATE INDEX idx_feature_relation_revision_alive
    ON feature_relation(revision_id) WHERE deleted_at IS NULL;
```

## 操作类型

`type` 取值(不按对象细分成 `CREATE_CHANNEL`/`CREATE_ZONE`……,`feature_type` 放在 payload 里,减少 type 数量,新增对象子类型不需要新增 type):

- `CREATE_FEATURE`:payload = `{featureId, featureType, geometry, properties}`
- `UPDATE_FEATURE`:payload = `{featureId, geometry, properties}`(整体覆盖式更新,不支持字段级 PATCH)
- `DELETE_FEATURE`:payload = `{featureId}`
- `CREATE_RELATION`:payload = `{relationId, relationType, fromFeatureId, toFeatureId}`
- `DELETE_RELATION`:payload = `{relationId}`

## 结构性校验规则

写入时只校验结构完整性,不校验质量(蓝图"最低质量要求"列的内容——最小长度、连续性、方向兼容、地面置信度、闭合、非自交等——全部推迟到 M2):

| feature_type | 几何形状要求(GeoJSON) | properties 必填键(照抄蓝图 4.2) |
|---|---|---|
| CHANNEL(通道) | LineString,坐标点数 ≥ 2 | `direction`、`widthMeters`、`speedLimitKph`、`enabled` |
| ZONE(区域) | Polygon,外环首尾坐标相同且坐标点数 ≥ 4 | `zoneType`、`enabled`(`speedLimitKph` 可选) |
| WAYPOINT(任务点) | Point,恰好 1 个坐标 | `taskType`、`label`、`headingDeg` |
| DOCK(停靠点) | Point,恰好 1 个坐标 | `dockType`、`headingDeg`、`clearanceMeters` |
| FACILITY(设施) | LineString,坐标点数 ≥ 2 | `facilityType`、`riskLevel` |

其它结构性规则:
- `UPDATE_FEATURE`/`DELETE_FEATURE` 引用的 `featureId` 必须在同一草稿(`revisionId`)下存在且 `deleted_at IS NULL`,否则整批拒绝。
- `CREATE_RELATION` 的 `fromFeatureId`/`toFeatureId` 必须在同一草稿下存在且未被软删除——这就是蓝图 9.3 节 `FeatureModule` "必须测试"列里的"关系完整性"。
- `relationType` 必须是 `CONNECTS`/`BELONGS_TO`/`APPLIES_RULE`/`ASSOCIATED_TASK` 之一。
- **`DELETE_FEATURE` 级联软删除关联关系**:删除一个对象时,同一事务里把所有以它为 `from_feature_id`/`to_feature_id` 的存活 `feature_relation` 一并软删除。不这样做的话,"关系完整性"这条不变量会被打破——查询存活关系会出现指向已删除对象的悬空引用,而且要求客户端每次删除对象前都记得手动补发对应的 `DELETE_RELATION` 不现实(客户端未必知道所有引用它的关系)。级联删除的关系不单独产生 `edit_operation` 日志条目(避免一次 `DELETE_FEATURE` 在日志里膨胀成不可预期数量的条目),只在 `feature_relation.deleted_at` 打时间戳,可从 `DELETE_FEATURE` 这条日志的时间戳与 `feature_relation` 自身的 `deleted_at` 关联复原。

任一操作结构性校验失败,整批(含已经通过校验的其它操作)一律拒绝、零写入——与 M1-1 "整批原子提交"的语义保持一致。

## REST 端点

- `POST /api/v1/map-revisions/{revisionId}/feature-operations`——批次提交编辑操作,`MAP_EDITOR`,请求头 `X-Lock-Token`(透传给 `RevisionService.submitOperations`)
- `GET /api/v1/map-revisions/{revisionId}/features`——列出草稿下全部存活语义对象,`MAP_EDITOR`/`MAP_REVIEWER`/`DEPLOYMENT_MANAGER`/`SYSTEM_WORKER`
- `GET /api/v1/map-revisions/{revisionId}/relations`——列出草稿下全部存活关系,同上角色

## Contracts 新增

`packages/contracts/openapi/studio-api.yaml` 新增:

- Schema:`SemanticFeature`(id/revisionId/featureType/geometry/properties/createdAt/updatedAt)、`FeatureRelation`(id/revisionId/relationType/fromFeatureId/toFeatureId/createdAt)。**不新增**请求/响应包装类型——`POST .../feature-operations` 的请求体/响应体直接复用 M1-1 已有的 `SubmitOperationsRequest`(expectedVersion/operations)/`SubmitOperationsResponse`(version/appliedCount),`operations` 数组元素直接复用 `EditOperationInput`(operationId/type/payload)。三者形状与本模块所需完全一致(`FeatureController` 内部就是把请求体原样转发给 `RevisionService.submitOperations(...)`),没有必要为同一个形状定义第二套同名类型。
- `ErrorCode` 新增:
  - `FEATURE_VALIDATION_ERROR`(400):结构性校验失败——必填属性缺失、几何形状非法、`UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION` 引用的对象不存在或已被软删除、`relationType` 非法值。
  - `FEATURE_CONFLICT`(409):`CREATE_FEATURE`/`CREATE_RELATION` 的 `featureId`/`relationId` 已被另一个 `operationId` 占用(与 `LOCK_CONFLICT`/`REVISION_CONFLICT` 同属"409 = 与既有状态冲突"这一分类,风格一致)。
- 路径:`POST /map-revisions/{revisionId}/feature-operations`、`GET /map-revisions/{revisionId}/features`、`GET /map-revisions/{revisionId}/relations`

## 测试计划

对应 CLAUDE.md `FeatureModule` 必须测试项(空间几何约束、软删除、关系完整性):

- **结构性校验**:五类对象各自的必填属性缺失/齐全;几何形状非法(LineString 少于 2 点、Polygon 未闭合、Point 坐标数不对);`UPDATE_FEATURE`/`DELETE_FEATURE` 引用不存在或已软删除的 `featureId`。
- **关系完整性**:`CREATE_RELATION` 的端点在同一草稿下存在/不存在/已软删除;`relationType` 非法值。
- **软删除**:`DELETE_FEATURE` 后 `GET .../features` 查不到该对象,但数据库记录仍在(`deleted_at` 非空);`feature_relation` 同理。
- **级联软删除**:对一个存在存活关系引用的对象执行 `DELETE_FEATURE`,该操作成功后引用它的 `feature_relation` 也被软删除(`GET .../relations` 查不到),但物理记录仍在;确认级联删除与显式 `DELETE_RELATION` 互不冲突(先手动删除关系、再删除对象,不会因为关系已经软删除而报错)。
- **跨草稿隔离**:草稿 A 的 `semantic_feature` 在草稿 B 的查询结果里不出现。
- **幂等重放**:
  - 真重试:同一 `operationId` + 同一 `featureId` 的 `CREATE_FEATURE` 提交两次,第二次静默成功、不产生重复对象,查询结果与第一次提交后一致。
  - ID 冲突:不同 `operationId` 但复用已存在的 `featureId` 提交 `CREATE_FEATURE`,整批以 `FEATURE_CONFLICT`(409)拒绝,且不覆盖已存在对象的内容。
- **原子性**:批次里一条操作结构性校验失败时,批次里其它操作也不落库(整批回滚,包括 `edit_operation` 日志与 `semantic_feature`/`feature_relation`)。
- **锁/版本集成**:未持锁或版本过期时提交 `feature-operations` 返回 `LOCK_CONFLICT`/`REVISION_CONFLICT`,不产生任何 `semantic_feature` 写入(复用 `RevisionModule` 已验证的行为,这里只需确认 `FeatureModule` 正确透传、事务正确回滚)。

## 不在范围内(留到 M2/M3 或后续 M1 子计划)

- 任何跨对象空间/拓扑质量校验(自交、断连、方向兼容、地面置信度、最小长度、覆盖范围)——M2 `ValidationModule`
- PostGIS geometry 列、空间索引、`ST_*` 查询函数——M2 引入
- 前端三维拾取、贴地锚点、编辑工具 UI、属性检查器——M1-3(拾取)/M1-4(工具与保存队列)
- 字段级 PATCH 更新(当前 `UPDATE_FEATURE` 是整体覆盖式)——如证明是真实需求再加
- `feature_type` 子类型(`zoneType`/`taskType`/`dockType`/`facilityType`)取值范围的枚举校验——M1-2 只校验必填键存在,不校验值域,值域校验留给前端表单或后续加固

## M1-2 完成后交给后续里程碑的契约

- `FeatureService` 的公开方法(批次提交、按草稿查询对象/关系)是 M1-3/M1-4 前端与未来 M2 `ValidationModule` 读取当前状态的唯一入口。
- `semantic_feature`/`feature_relation` 的 `TEXT` 几何/属性列在 M2 引入 PostGIS 时需要新增 `geometry`/`jsonb` 类型列并做一次性回填迁移,不是破坏性变更。
- `edit_operation.type` 新增 5 个 `FeatureModule` 定义的取值(`CREATE_FEATURE`/`UPDATE_FEATURE`/`DELETE_FEATURE`/`CREATE_RELATION`/`DELETE_RELATION`),M1-1 交接契约里"具体取值由 M1-2 定义"在此落地,后续模块新增操作类型需在自己的模块文档里追加记录、不能与这 5 个已占用的名字冲突。
