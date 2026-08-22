# M1-3 子阶段 B(第二片):DOCK 编辑工具 设计规格

## 背景与目标

M1-3 子阶段 B 第一片(CHANNEL)已完成并合并,验证了折线类对象复用编辑地基这条路径成立。本文档是第二片——**DOCK(停靠点:充电点/停靠点)**。DOCK 是蓝图 4.2 节"停靠域"对象,几何是纯 `Point Z`(与 WAYPOINT 同构,不是折线),交互上直接复用 WAYPOINT 的"单击拾取 → 建对象"模式,不需要 CHANNEL 那套"多点累计 + 双击结束"的复杂状态机。

选 DOCK 而不是 ZONE 作为第二片,是因为 ZONE 有一个真实的产品级阻塞:[ADR-0001](../../adr/0001-lanelet2-mapping-vertical-slice.md) 第 6 节记录 `zoneType` 的具体取值(禁行区/电子围栏等)取决于"Autoware 自带规划模块与团队自研算法的分工边界",用户已明确要求暂缓决策。DOCK 没有这个问题,可以直接推进。

## 前置阅读

[ADR-0001](../../adr/0001-lanelet2-mapping-vertical-slice.md) 第 4 节"充电桩 = 定位锚点"是本片唯一需要特别注意的产品决策:选择 Local 坐标基准后机器人开机没有 GNSS 初始位姿,保安机器人的解法是"开机停在充电桩上,充电桩已知位姿直接作为 NDT 初始位姿"——这让 `CHARGING_DOCK` 从"六类对象之一"升级为定位链路的起点,ADR 原文记录"需要新增 `isLocalizationAnchor` 标志和对应的 `BIZ-3xx` 质量门禁(没有定位锚点的地图禁止构建)"。

`BIZ-3xx` 质量门禁本身是 M2 `ValidationModule` 的职责,不在本片范围。但 `isLocalizationAnchor` 这个数据字段——如果现在不让工程师在编辑期标记"这个充电点是定位锚点",M2 门禁上线时会发现历史数据里没有这个信息可查。本片把它作为 DOCK 属性表单的一个可选字段纳入,不要求后端改动(见下方"与后端契约的对应关系")。

## 范围边界

**做**:
- 新增 `create-dock` 工具模式:单击拾取贴地落点(完全复用 `pickGround`/`pickGroundFlat`,与 WAYPOINT 同一套判定,不新增拾取逻辑)
- `DOCK` 创建 / 编辑 / 删除工具与属性表单(`dockType`/`headingDeg`/`clearanceMeters`/`isLocalizationAnchor`)
- `DOCK` marker 渲染(选中态高亮)、点击选中已有 `DOCK`
- 复用子阶段 A/B 第一片已验证的自动保存节流、锁冲突/版本冲突/结构校验错误处理——不新增任何冲突处理分支

**不做**:
- ZONE/FACILITY/关系连接工具——后续切片
- `BIZ-3xx`"没有定位锚点禁止构建"质量门禁——M2 `ValidationModule` 职责,前端不做任何"通过/失败"判定,`isLocalizationAnchor` 在本片只是一个可勾选的属性,不触发任何前端校验逻辑
- 后端/契约改动——`FeatureStructuralValidator` 对 DOCK 的规则(`Point`、`dockType`/`headingDeg`/`clearanceMeters`)在 M1-2 就已就位

## 架构

### 与后端契约的对应关系(确认:零改动)

`services/studio-api/.../feature/FeatureStructuralValidator.java`:

```java
"DOCK", List.of("dockType", "headingDeg", "clearanceMeters")  // 必填属性
"DOCK", "Point"                                                 // 期望几何类型
```

M1-2 阶段的测试夹具(`docs/superpowers/plans/2026-08-13-m1-2-feature-module.md`)已经用 `{"dockType":"CHARGING","headingDeg":0,"clearanceMeters":1}` 验证过这个形状,`dockType` 取值用的是 `"CHARGING"` 这个简写(不是蓝图 6.3 节 TypeScript 类型草图里的 `"CHARGING_DOCK"`——那份类型草图是蓝图最初"每个具体种类各自独立成一个顶层对象"的设计草图,M1-2 实际落地时已经收敛成"5 个 `featureType` 大类 + 各自的 `xxxType` 子属性"这个更简单的模型,`taskType`/`dockType` 的实际取值都是简写,不是把 `FeatureKind` 原样照抄)。本片沿用 M1-2 已建立的 `CHARGING`/`PARKING` 简写惯例。

`isLocalizationAnchor` **不加入** `FeatureStructuralValidator` 的必填属性列表——`properties` 字段是 `additionalProperties: true`,前端在 payload 里多带一个可选布尔字段,后端结构校验不会拒绝也不需要感知它的存在。这样满足 ADR 要求的"编辑期能标记定位锚点",同时保持 M1-3B 系列"后端零改动"的一贯做法。

`DOCK` 的 `CREATE_FEATURE` payload:

```json
{
  "featureId": "<uuid>",
  "featureType": "DOCK",
  "geometry": { "type": "Point", "coordinates": [x, y, z] },
  "properties": {
    "dockType": "CHARGING",
    "headingDeg": 180,
    "clearanceMeters": 1.5,
    "isLocalizationAnchor": true
  }
}
```

### `dockType`/`isLocalizationAnchor` 取值

| 字段 | 取值 | 说明 |
|---|---|---|
| `dockType` | `CHARGING` \| `PARKING` | 充电点 / 普通停靠点,沿用 M1-2 夹具已验证的简写 |
| `isLocalizationAnchor` | `boolean`,默认 `false` | 仅对 `dockType === "CHARGING"` 的对象有实际意义(定位锚点必须是充电桩);表单不因 `dockType !== "CHARGING"` 禁用该勾选框——避免前端替后端做本该属于 M2 `BIZ-3xx` 门禁的业务判定,只是默认给 `false` |

### 模块改动

延续子阶段 A/B 第一片建立的模块边界,不新建模块:

| 模块 | 改动 |
|---|---|
| `editor-tools/toolStore.ts` | `ToolMode` 新增 `"create-dock"`;`draft` 判别联合类型新增 `PendingDockDraft`(`{featureType:"DOCK", featureId, position}`,形状与 `PendingWaypointDraft` 完全一致);新增 `startDockDraft(featureId, position)` action(与 `startWaypointDraft` 同构,不复用同一个 action——两者语义上是不同对象类型的草稿,保持 `PendingDraft` 判别联合的清晰性优先于省一个函数) |
| `editor-tools/dockOperations.ts`(新建) | `DOCK_TYPES` 常量(`{value,label}[]`)、`DockFormValues` 类型、`buildCreateDockOperation`/`buildUpdateDockOperation`(镜像 `waypointOperations.ts` 的两个同名函数,payload 形状换成 DOCK 的四个属性) |
| `scene-renderer/DockMarker.ts`(新建) | `buildDockMarker(feature, selected)`:占位几何体(复用 `WaypointMarker.ts` 的"朝向 headingDeg 的圆锥"设计,颜色区分于 WAYPOINT 避免视觉混淆),`group.userData.featureId` 复用点击拾取回查机制 |
| `scene-renderer/SceneCanvas.tsx` | 点击事件桥接新增 `create-dock` 分支(复用 Task 7 已抽出的 `pickGroundAtClientPoint` 辅助函数,不新增拾取逻辑);marker 同步 `useEffect` 按 `featureType` 新增 `DOCK` 分支 |
| `feature-inspector/DockForm.tsx`(新建) | `dockType`(枚举下拉)/`headingDeg`(数值输入,复用 `useNativeValueSync`)/`clearanceMeters`(数值输入)/`isLocalizationAnchor`(复选框);表单结构复用 `WaypointForm.tsx`/`ChannelForm.tsx` 已验证的模式 |
| `feature-inspector/FeatureInspectorPanel.tsx` | 新增 `draft?.featureType === "DOCK"` 与 `selectedFeature?.featureType === "DOCK"` 两个分支,与 WAYPOINT/CHANNEL 并列 |
| `editor-tools/ToolBar.tsx` | 新增"创建停靠点"按钮 |
| `scene-renderer/StatusBar.tsx` / `App.tsx` | 新增 `dockCount` 统计与展示(`停靠点:{dockCount}`) |

## 全局约束

延续子阶段 A/B 已确立、本片同样适用的约束:编辑锁令牌只存内存、拾取失败必须阻塞不得虚构 Z 值、`operationId` 固定不变、`revision-store` 不碰场景对象、写操作只经 `enqueueOperation` 入队、全部新文件 `.js` 后缀导入、`additionalProperties:true` 字段读取用 `as unknown as X` 两段式断言。本片额外约束:

1. **`isLocalizationAnchor` 在前端不做任何"是否合法"的判定**——不检查同一草稿里是否已存在另一个定位锚点、不检查 `dockType` 是否为 `CHARGING`。这类跨对象/业务规则校验是 M2 `ValidationModule` 的 `BIZ-3xx` 门禁职责,前端提前做只会产生"前端说不行、后端说可以"或反过来的不一致。

## 数据流

### DOCK 创建(单击拾取,与 WAYPOINT 完全同构)

```
用户选中"创建停靠点"工具(setMode("create-dock"))
  → 点击画布
    → pickGroundAtClientPoint(与 WAYPOINT/CHANNEL 共用的贴地拾取辅助函数)
      confident:false → setPickError("无法确定落点,请在点云密集处重试")
      confident:true  → startDockDraft(uuid(), pick.position)
        → draft = { featureType: "DOCK", featureId, position }
        → feature-inspector 打开 DockForm(dockType 默认空、headingDeg 默认 0、
          clearanceMeters 默认 1.5、isLocalizationAnchor 默认 false)
用户确认表单
  → buildCreateDockOperation(uuid(), draft.featureId, draft.position, values)
  → enqueueOperation(...)
```

### DOCK 编辑 / 删除

与 WAYPOINT/CHANNEL 完全一致的模式:选中已有 DOCK → `DockForm` 展示当前 `properties` → 确认 → `UPDATE_FEATURE`;删除 → 二次确认 → `DELETE_FEATURE`(复用已有的通用 `buildDeleteFeatureOperation`)。

## 测试计划

- **单元测试**(纯函数,Vitest):
  - `buildCreateDockOperation`/`buildUpdateDockOperation`:payload 形状校验(geometry.type/coordinates、properties 四个字段齐全,含 `isLocalizationAnchor`)
  - `buildDockMarker`:占位坐标、选中态变色(镜像 `WaypointMarker.test.ts`)
- **组件测试**(Vitest + Testing Library):
  - `DockForm` 必填校验(`dockType` 未选中/`headingDeg`/`clearanceMeters` 非法数值时阻止提交)、`isLocalizationAnchor` 复选框默认值与切换
  - `FeatureInspectorPanel` 新增 DOCK 分派用例(draft 是 DOCK 时渲染 DockForm 而非 WaypointForm/ChannelForm)
  - **注意(M1-3B 第一片的教训)**:任何需要"点击后立刻查询新渲染出的 DOM 元素"的测试用例(比如 DockForm 的二次确认删除按钮)必须用 `fireEvent.click(...)`,不能用裸 `element.click()`——后者在本仓库的 Vitest + jsdom 环境下不保证同步 flush,第一片 Task 4 已经在这个坑上踩过一次并修复过。
- **集成/e2e**(Playwright,复用 `registerFixture` 夹具):
  - `MAP_EDITOR` 打开会话 → 选中"创建停靠点" → 点击画布(复用 `waypoint-editing.spec.ts` 已验证过的 `(560,308)` 坐标)→ 填写表单(`dockType=CHARGING`,勾选 `isLocalizationAnchor`)→ 确认 → 等待自动保存完成 → 刷新页面 → DOCK 仍在
  - 拾取失败时显示阻塞提示,不产生对象(复用 WAYPOINT 的等价用例模式)

## 不在范围内

- ZONE/FACILITY/关系连接工具——后续切片
- `BIZ-3xx` 定位锚点质量门禁——M2 `ValidationModule`
- 锚点级编辑(DOCK 是单点对象,不适用;此说明仅为与 CHANNEL 保持文档结构一致而列出,DOCK 本身没有这个概念)

## 交给后续切片的契约

- `startDockDraft`/`PendingDockDraft` 与 `startWaypointDraft`/`PendingWaypointDraft` 保持同构但不合并成一个通用 action——这是本片对"要不要为单点类对象抽象一个通用 `startPointDraft(featureType, featureId, position)`"这个问题的显式选择:两个对象独立的 `xxxOperations.ts`/`XxxForm.tsx` 已经是各自独立文件,store action 层面提前合并收益不大(参数形状完全一样但语义不同),真正值得抽的是 `FeatureFormShell`(M1-3B 第一片整分支评审已提出,建议在写第三个 `XxxForm.tsx` 前动手,本片是那个"第三个"——如果本片实现时发现 `DockForm.tsx` 与 `WaypointForm.tsx`/`ChannelForm.tsx` 重复度确实高到难以忍受,应该现在就抽,不要拖到第四片)。
