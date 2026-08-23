# M1-3 子阶段 B(第一片):CHANNEL 编辑工具 设计规格

## 背景与目标

M1-3 子阶段 A(编辑地基 + WAYPOINT 端到端打通)已完成并合并,`implementation-status.md` 里标记子阶段 A 完成后解锁的"CHANNEL/ZONE/DOCK/FACILITY 工具、关系连接"进入子阶段 B。子阶段 B 覆盖四类对象 + 关系连接工具,范围仍然偏大;延续 M0-6/M1-1→M1-2→M1-3A 的节奏,继续按对象逐个切片:本文档只覆盖**子阶段 B 的第一片——CHANNEL(巡逻通道)**,ZONE/DOCK/FACILITY/关系连接工具留给后续独立的 spec/plan。

CHANNEL 是六类语义对象里除 WAYPOINT 外优先级最高的一类——蓝图 4.1 节"通行域"分类里唯一的核心对象,也是 [ADR-0001](../../adr/0001-lanelet2-mapping-vertical-slice.md) 纵向切片验证 Lanelet2 映射规则时专门验证过的对象类型。本片目标是复用子阶段 A 打通的编辑协议地基(编辑锁、`pendingOperations` 节流提交、冲突处理),验证"连续贴地落点 → 双击结束 → 建对象 → 提交 → 保存 → 刷新后仍在"这条链路对**折线类**(而非 WAYPOINT 的单点类)对象同样成立。

## 前置阅读(强制)

开始本片任何实现前必须已读 [ADR-0001](../../adr/0001-lanelet2-mapping-vertical-slice.md)。关键结论对本片的直接影响:

1. **端点拓扑缝合是 M2 Builder 的强制前置步骤,不是本片的阻塞项**——ADR 原文明确"这个待定问题(禁行区等对象建模方式)不阻塞的部分:端点拓扑缝合缺口对巡逻通道(CHANNEL)这类明确走 Lanelet2 的对象无条件成立,与这个待定问题无关,可以先推进契约修改"。本片只需要让 CHANNEL 的 `geometry.coordinates` 忠实记录工程师实际点击的贴地坐标,不需要在前端做任何端点吸附/合并——容差范围内的端点合并是 M2 Builder 读取冻结草稿时做的空间计算,不是编辑期的几何约束。
2. **`direction` 属性决定 Builder 阶段拆几条 lanelet**,不是本片要处理的问题,但决定了本片属性表单要暴露哪个字段——最小闭环止步于"把这个属性存对",不做方向兼容性校验(那是 M2 `ValidationModule` 的 `TOPO-201` 门禁职责)。

## 范围边界

**做**:
- 新增 `create-channel` 工具模式:在地面连续点击落点(每次点击复用子阶段 A 的 `pickGround`/`pickGroundFlat` 贴地判定),双击结束绘制
- `CHANNEL` 创建 / 编辑 / 删除工具与属性表单(`direction`/`widthMeters`/`speedLimitKph`/`enabled`)
- `CHANNEL` 折线 marker 渲染(选中态高亮)、点击选中已有 `CHANNEL`
- 复用子阶段 A 的自动保存节流、锁冲突/版本冲突/结构校验错误处理——**不新增任何冲突处理分支**,`enqueueOperation` 之后的整条链路对 CHANNEL 和 WAYPOINT 完全一致

**不做**(推给后续切片或子阶段 C):
- ZONE(闭合环)/DOCK/FACILITY 工具、关系连接工具——子阶段 B 后续切片
- 锚点级编辑(蓝图 4.1 节"可插入、删除、拖动锚点")——本片只做整条折线的创建/替换/删除,不支持编辑单个中间顶点;这是蓝图明确列出的能力但超出"打通协议闭环"这个最小切片目标,与子阶段 A 对 WAYPOINT 推迟精细贴地判定是同一种取舍
- 折线自相交、最小长度、方向兼容性等质量校验——M2 `ValidationModule` 的 `GEO-101`/`TOPO-201` 门禁职责,前端不做任何"通过/失败"判定
- 左侧图层栏——子阶段 B 收尾时(ZONE/DOCK/FACILITY 都齐了)一起做,当前多类对象共存的价值还没充分体现
- 后端/契约改动——见下方"与后端契约的对应关系",M1-2 已经把 `FeatureModule` 做成通用的,CHANNEL 不需要新增后端代码

## 架构

### 与后端契约的对应关系(确认:零改动)

`services/studio-api/.../feature/FeatureStructuralValidator.java` 在 M1-2 阶段就已经是**按 `featureType` 查表**的通用实现,`CHANNEL` 的结构校验规则已经就位,不需要本片新增或修改任何后端代码:

```java
"CHANNEL", List.of("direction", "widthMeters", "speedLimitKph", "enabled")  // 必填属性
"CHANNEL", "LineString"                                                     // 期望几何类型(≥2 个坐标点)
```

`packages/contracts/openapi/studio-api.yaml` 的 `SemanticFeature.geometry`/`properties` 本来就是 `additionalProperties: true` 的通用形状,`featureType: "CHANNEL"` 已经在枚举描述里(第 789 行),不需要新增 schema。`revision-store` 的 `enqueueOperation(operation: EditOperationInput)` 与 `useEffectiveFeatures()` 同样是按 `featureType` 无关的通用实现(子阶段 A 已验证),CHANNEL 直接复用,不修改 `revision-store` 任何文件。

`CHANNEL` 的 `CREATE_FEATURE` payload 需满足:

```json
{
  "featureId": "<uuid>",
  "featureType": "CHANNEL",
  "geometry": { "type": "LineString", "coordinates": [[x1,y1,z1],[x2,y2,z2], ...] },
  "properties": { "direction": "FORWARD", "widthMeters": 2.4, "speedLimitKph": 8, "enabled": true }
}
```

### `direction` 枚举取值(本片新定义,契约里只是 `string`,不是 schema 层枚举约束)

蓝图 7.3 节示例只给出一个值(`"BIDIRECTIONAL"`),没有穷举完整枚举。本片定义两个值:

| 值 | 含义 |
|---|---|
| `FORWARD` | 仅沿坐标序列方向(第一个点 → 最后一个点)单向通行 |
| `BIDIRECTIONAL` | 双向通行 |

不设 `BACKWARD`:折线本身有隐含方向(坐标点的先后顺序),需要反向单行的通道直接反过来点(先点终点后点起点),不需要额外枚举值表达同一件事——避免"方向属性"和"坐标点顺序"两套东西同时表达方向、彼此可能矛盾。M2 Builder 拆分 lanelet 时,`BIDIRECTIONAL` 按坐标序列生成正向 lanelet + 反向 lanelet 两条(具体拆分逻辑属于 M2 范围,本片不实现)。

### 模块改动

延续子阶段 A 建立的模块边界,不新建模块:

| 模块 | 改动 |
|---|---|
| `editor-tools/toolStore.ts` | `ToolMode` 新增 `"create-channel"`;`draft` 从 WAYPOINT 专属类型改为按 `featureType` 判别的联合类型;新增独立于 `draft` 的"正在绘制中"状态 `channelDraftPoints`(落点尚未通过双击确认,不会让 `feature-inspector` 弹出表单) |
| `editor-tools/channelOperations.ts`(新建) | `CHANNEL_DIRECTIONS` 常量、`ChannelFormValues` 类型、`buildCreateChannelOperation`/`buildUpdateChannelOperation`、`finalizeChannelDraftPoints`(双击结束时的去重纯函数,见下方"数据流") |
| `scene-renderer/ChannelMarker.ts`(新建) | `buildChannelMarker(feature, selected)`:按 `geometry.coordinates` 建 `THREE.Line`,选中态变色,`group.userData.featureId` 复用子阶段 A 已有的点击拾取回查机制 |
| `scene-renderer/SceneCanvas.tsx` | 点击/双击事件桥接新增 `create-channel` 分支;marker 同步 `useEffect` 按 `featureType` 分派到 `buildWaypointMarker`/`buildChannelMarker`;新增绘制中的折线预览渲染(读 `toolStore.channelDraftPoints`);点击选中用的 `Raycaster` 显式设置 `params.Line.threshold`(默认值对细线选中过严格,复用 `pickGroundFlat.ts`/`SceneCanvas.tsx` 缩放拾取已经验证过的 0.3 阈值量级) |
| `feature-inspector/ChannelForm.tsx`(新建) | `direction`(枚举下拉)/`widthMeters`/`speedLimitKph`(数值输入)/`enabled`(复选框);表单结构复用 `WaypointForm.tsx` 已验证的"文本类输入用 `defaultValue` + 原生事件同步"模式(`useNativeValueSync`,提到 `feature-inspector` 内部共享工具函数,避免两个表单重复实现同一段 DOM 补丁逻辑) |
| `feature-inspector/FeatureInspectorPanel.tsx` | 按 `draft.featureType`/`selectedFeature.featureType` 分派到 `WaypointForm` 或 `ChannelForm`,不再硬编码只处理 WAYPOINT |
| `editor-tools/ToolBar.tsx` | 新增"创建通道"按钮 |
| `scene-renderer/StatusBar.tsx` / `App.tsx` | 新增 `channelCount` 统计与展示(`通道:{channelCount}`) |

## 全局约束

延续子阶段 A 已确立、本片同样适用的约束(不重复推导):编辑锁令牌只存内存、拾取失败必须阻塞不得虚构 Z 值、`operationId` 固定不变、`revision-store` 不碰场景对象、写操作只经 `enqueueOperation` 入队。本片新增两条:

1. **`channelDraftPoints`(绘制中状态)与 `draft`(待确认状态)严格分离**:前者是"用户正在点,还没决定要不要提交"的纯 UI 状态,后者是"点够了、双击确认、等表单提交"的状态——只有后者存在时 `feature-inspector` 才弹表单,这个边界必须保持,否则用户每点一下地面就弹一次表单,体验不可用。
2. **CHANNEL 折线的坐标顺序即最终提交顺序,前端不做任何重排序/去重(双击确认时去掉双击手势本身产生的重复点除外,见下方"数据流")**——工程师点击的先后顺序直接决定 `direction=FORWARD` 时的通行方向语义,重排序会静默改变通道方向这个业务语义,比不重排更危险。

## 数据流

### CHANNEL 创建(连续落点 + 双击结束)

```
用户选中"创建通道"工具(setMode("create-channel"))
  → 点击画布(第 1 次)
    → pickGround/pickGroundFlat(与子阶段 A WAYPOINT 完全相同的贴地判定)
      confident:false → setPickError("无法确定落点,请在点云密集处重试"),不追加点
      confident:true  → channelDraftPoints 从 null 变为 [point1]
                        → SceneCanvas 渲染一条只有 1 个端点的预览折线(单点暂不成线,
                          先渲染一个小标记占位,累计到 2 个点后才是真正的折线)
  → 继续点击(第 2..N 次,同样走 pickGround 判定)
    → 每次成功追加到 channelDraftPoints,预览折线实时更新
  → 双击(dblclick 事件,浏览器规范下会先触发两次 click 再触发 dblclick,
     所以此时 channelDraftPoints 已经把双击手势的第二次点击也算成了一个点)
    → finalizeChannelDraftPoints(channelDraftPoints):
        - 去掉数组最后一个点(双击手势第二次点击追加的、不代表用户真实意图的重复点)
        - 剩余点数 < 2 → 返回 null(不构成合法 LineString)
        - 剩余点数 >= 2 → 返回去重后的点数组
      结果为 null → setPickError("通道至少需要 2 个落点,已取消本次绘制"),
        清空 channelDraftPoints,不产生 draft
      结果非 null → draft = { featureType: "CHANNEL", featureId: uuid(), points: 结果 },
        清空 channelDraftPoints(预览折线消失,marker 渲染尚未出现——与 WAYPOINT
        一致,marker 只在 enqueueOperation 之后通过 useEffectiveFeatures 出现)
        → feature-inspector 打开 ChannelForm(direction/widthMeters/speedLimitKph/
          enabled,widthMeters 默认 2.0、speedLimitKph 默认 5、enabled 默认 true,
          与 WaypointForm 的 headingDeg 默认 0 同一约定:给出合理默认值而不是留空,
          减少必填项对工程师的打断)
用户确认表单
  → 生成 EditOperationInput{operationId: uuid(), type: "CREATE_FEATURE",
      payload: {featureId, featureType: "CHANNEL", geometry: {type:"LineString",
      coordinates: points.map(p => [p.x,p.y,p.z])}, properties}}
  → enqueueOperation(...)(子阶段 A 已验证的节流提交器接管,不新增任何提交逻辑)
```

### 取消绘制中的通道

```
用户按 Escape(mode === "create-channel" 且 channelDraftPoints 非空)
  → 清空 channelDraftPoints,预览折线消失,不产生任何操作
用户切换到其它工具模式(setMode(...))
  → 复用 WAYPOINT 已有的"切换模式清空草稿"逻辑,同时清空 channelDraftPoints
```

### CHANNEL 编辑 / 删除

与 WAYPOINT 完全一致的模式,只是表单换成 `ChannelForm`、geometry 换成 LineString:选中已有 CHANNEL → `ChannelForm` 展示当前 `properties`(不支持编辑坐标,见"范围边界"的锚点级编辑说明)→ 确认 → `UPDATE_FEATURE`;删除 → 二次确认 → `DELETE_FEATURE`(复用子阶段 A 已有的通用 `buildDeleteFeatureOperation`,不需要 CHANNEL 专属实现)。

## 测试计划

- **单元测试**(纯函数,Vitest):
  - `finalizeChannelDraftPoints`:点数 0/1(去重后 <2)→ null;点数 2(去重后 =1)→ null;点数 3(去重后 =2)→ 返回前两点;点数 N(去重后 =N-1)→ 返回前 N-1 点,顺序不变
  - `buildCreateChannelOperation`/`buildUpdateChannelOperation`:payload 形状校验(geometry.type/coordinates 顺序、properties 四个字段齐全)
  - `buildChannelMarker`:折线端点坐标、选中态变色(镜像 `WaypointMarker.test.ts` 的断言模式)
- **组件测试**(Vitest + Testing Library):
  - `ChannelForm` 必填校验(`direction` 未选中/`widthMeters`/`speedLimitKph` 非法数值时阻止提交)
  - `FeatureInspectorPanel` 按 `featureType` 正确分派到 `WaypointForm`/`ChannelForm`(新增两个用例:draft 是 CHANNEL 时渲染 ChannelForm 而非 WaypointForm;反之亦然)
  - `ToolBar` 新增按钮的 `aria-pressed` 状态切换
- **集成/e2e**(Playwright,复用子阶段 A 的 `registerFixture` 夹具):
  - `MAP_EDITOR` 打开会话 → 选中"创建通道" → 连续点击画布两个不同位置 → 双击第二个位置结束 → 填写表单确认 → 等待自动保存完成 → 刷新页面 → CHANNEL 仍在(验证折线类对象的协议闭环与 WAYPOINT 单点类对象同样成立)
  - 双击结束时累计点数不足 2 个 → 显示阻塞提示,不产生表单/对象

## 不在范围内(留到后续切片或 M2)

- ZONE/DOCK/FACILITY 工具、关系连接工具——子阶段 B 后续切片,与本片相同的模式(新建 `xxxOperations.ts`/`XxxForm.tsx`/`XxxMarker.ts`,`FeatureInspectorPanel` 继续按 `featureType` 扩展分派分支)
- 锚点级编辑(插入/删除/拖动折线中间顶点)
- 折线自相交、最小长度、端点拓扑缝合校验——M2 `ValidationModule`/`lanelet2-builder`
- 左侧图层栏

## 交给后续切片的契约

- `FeatureInspectorPanel` 的"按 `featureType` 分派表单组件"这个模式是后续 ZONE/DOCK/FACILITY 切片的固定接口:新表单组件只需要接同一套 `mode`/`initialValues`/`errorMessage`/`onSubmit`/`onCancel`/`onDelete` props 形状(`WaypointForm`/`ChannelForm` 共同验证过),在分派逻辑里加一个 `case`,不需要改动 `FeatureInspectorPanel` 的整体结构。
- `toolStore` 的"绘制中状态(如 `channelDraftPoints`)与待确认 `draft` 分离"这个模式是 ZONE(闭合环,同样需要连续落点)的直接可复用先例——ZONE 的收尾手势是"点击起点附近闭合"而不是双击,但"绘制中 vs 待确认"这个状态划分不变。
- `finalizeChannelDraftPoints` 处理的"双击手势产生的多余一次落点"这个坑,是任何后续需要多点绘制 + 双击结束交互的对象(FACILITY 设施线)会重新遇到的问题,不需要重新踩一遍。
