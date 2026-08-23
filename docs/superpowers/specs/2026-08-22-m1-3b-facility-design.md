# M1-3 子阶段 B(第三片):FACILITY 编辑工具 设计规格

## 背景与目标

M1-3 子阶段 B 第一片(CHANNEL)、第二片(DOCK)已完成并合并,验证了折线类对象(CHANNEL)和单点类对象(DOCK/WAYPOINT)两条路径都成立。本文档是第三片——**FACILITY(设施线:停止线/减速带/门禁线)**。

FACILITY 是蓝图 4.2 节"设施域"对象,几何是 `LINESTRING Z`,**与 CHANNEL 同属折线族**,不是单点对象。交互上直接复用 CHANNEL 已验证的"连续落点 → 双击结束 → 建对象"状态机,不新增任何多点绘制逻辑。FACILITY 与 CHANNEL 的唯一实质差异在属性表单:`facilityType`/`riskLevel`(无 CHANNEL 的 `widthMeters`/`direction`)。

选 FACILITY 作为第三片,是因为它是子阶段 B 剩余未阻塞对象里与 CHANNEL 结构最接近的一类——LineString 几何、多点累计绘制,可以直接镜像 CHANNEL 的实现路径,验证"折线族对象只需换属性表单即可复用全部编辑地基"这条结论。ZONE 因几何不同(Polygon 闭合环,需要新的"点击起点附近闭合"收尾手势,而非双击)和 `speedLimitKph` 可选字段,留作第四片单独处理。

## 前置阅读

无强制前置。FACILITY 没有类似 DOCK `isLocalizationAnchor` 或 CHANNEL `direction→lanelet 拆分` 的产品级关联决策:ADR-0001 §6.1 悬而未决的规划分工问题影响的是 ZONE 的 `zoneType` 取值语义和 M2 Builder 生成逻辑,不涉及 FACILITY 的 `facilityType`(停止线/减速带/门禁线更偏向静态约束标签,不依赖"机器人是否在开阔区域自由巡逻"这个决策)。本片只需要让 FACILITY 的 `geometry.coordinates` 忠实记录工程师点击的贴地坐标、`facilityType`/`riskLevel` 存对即可。

## 范围边界

**做**:
- 新增 `create-facility` 工具模式:在地面连续点击落点(复用 CHANNEL 的 `addChannelDraftPoint` 等价机制),双击结束绘制
- `FACILITY` 创建 / 编辑 / 删除工具与属性表单(`facilityType`/`riskLevel`)
- `FACILITY` 折线 marker 渲染(选中态高亮,颜色区分于 CHANNEL 避免视觉混淆)、点击选中已有 `FACILITY`
- 复用子阶段 A/B 已验证的自动保存节流、锁冲突/版本冲突/结构校验错误处理——不新增任何冲突处理分支

**不做**:
- ZONE 工具、关系连接工具——后续切片
- 折线锚点级编辑(插入/删除/拖动中间顶点)——与 CHANNEL 切片一致的推迟,本片只做整条折线的创建/替换/删除
- "设施与通道关系有效"(蓝图 4.2 门禁)等跨对象质量校验——M2 `ValidationModule` 职责,前端不做任何"通过/失败"判定
- 后端/契约改动——`FeatureStructuralValidator` 对 FACILITY 的规则(`LineString`、`facilityType`/`riskLevel`)在 M1-2 就已就位

## 架构

### 与后端契约的对应关系(确认:零改动)

`services/studio-api/.../feature/FeatureStructuralValidator.java`:

```java
"FACILITY", List.of("facilityType", "riskLevel")  // 必填属性
"FACILITY", "LineString"                            // 期望几何类型(≥2 个坐标点)
```

M1-2 阶段的测试夹具(`FeatureStructuralValidatorTest.java`)已经用 `lineString([0,0,0],[2,0,0])` + `{"facilityType": "STOP_LINE", "riskLevel": "LOW"}` 验证过这个形状。`facilityType`/`riskLevel` 取值用的是简写(沿用 M1-2 已建立的 `CHARGING`/`FORWARD` 等简写惯例,不是把蓝图历史 `FeatureKind` 类型草图原样照抄)。`packages/contracts` 的 OpenAPI `properties` 本就是 `additionalProperties: true` 通用形状,`featureType: "FACILITY"` 已在枚举描述里,不需要新增 schema。

`FACILITY` 的 `CREATE_FEATURE` payload:

```json
{
  "featureId": "<uuid>",
  "featureType": "FACILITY",
  "geometry": { "type": "LineString", "coordinates": [[x1,y1,z1],[x2,y2,z2], ...] },
  "properties": {
    "facilityType": "STOP_LINE",
    "riskLevel": "LOW"
  }
}
```

### `facilityType`/`riskLevel` 取值

| 字段 | 取值 | 说明 |
|---|---|---|
| `facilityType` | `STOP_LINE` \| `SPEED_BUMP` \| `GATE_LINE` | 停止线 / 减速带 / 门禁线,蓝图 4.2 "设施域"列出的三类,沿用 M1-2 夹具已验证的 `STOP_LINE` 简写 |
| `riskLevel` | `LOW` \| `MEDIUM` \| `HIGH` | 风险等级,三档分级;契约层只要求该键存在不校验取值,本片下拉给出三档默认值,沿用简写惯例 |

不引入"按 `facilityType` 联动 `riskLevel` 默认值"之类的前端业务规则——编辑工具是通用层,不替 M2 门禁做本该属于后端的语义判定。

### 模块改动

延续子阶段 A/B 建立的模块边界,不新建模块:

| 模块 | 改动 |
|---|---|
| `editor-tools/toolStore.ts` | `ToolMode` 新增 `"create-facility"`;`draft` 判别联合新增 `PendingFacilityDraft`(`{featureType:"FACILITY", featureId, points}`,形状与 `PendingChannelDraft` 完全一致);新增"绘制中"状态 `facilityDraftPoints`(与 `channelDraftPoints` 同构,不复用同一个字段——两者语义上是不同对象类型的绘制草稿,保持 `PendingDraft` 判别联合与 store 字段的清晰性优先于省一个数组) |
| `editor-tools/facilityOperations.ts`(新建) | `FACILITY_TYPES`/`RISK_LEVELS` 常量、`FacilityFormValues` 类型、`buildCreateFacilityOperation`/`buildUpdateFacilityOperation`(镜像 `channelOperations.ts`,payload 属性换成 FACILITY 的两个字段) |
| `scene-renderer/FacilityMarker.ts`(新建) | `buildFacilityMarker(feature, selected)`:按 `geometry.coordinates` 建 `THREE.Line`,颜色区分于 CHANNEL(CHANNEL 绿,本片用不同色避免两类折线在场景里混淆),`group.userData.featureId` 复用点击拾取回查机制 |
| `scene-renderer/SceneCanvas.tsx` | 点击/双击事件桥接新增 `create-facility` 分支(复用 `pickGroundAtClientPoint` 与 `finalizeChannelDraftPoints` 的等价去重逻辑);marker 同步 `useEffect` 按 `featureType` 新增 `FACILITY` 分支;绘制中预览读 `toolStore.facilityDraftPoints` |
| `feature-inspector/FacilityForm.tsx`(新建) | `facilityType`(枚举下拉)/`riskLevel`(枚举下拉);表单结构复用 `FeatureFormShell` + `useNativeValueSync` 已验证的模式 |
| `feature-inspector/FeatureInspectorPanel.tsx` | 新增 `draft?.featureType === "FACILITY"` 与 `selectedFeature?.featureType === "FACILITY"` 两个分支,与 WAYPOINT/CHANNEL/DOCK 并列 |
| `editor-tools/ToolBar.tsx` | 新增"创建设施线"按钮 |
| `scene-renderer/StatusBar.tsx` / `App.tsx` | 新增 `facilityCount` 统计与展示(`设施:{facilityCount}`) |

## 全局约束

延续子阶段 A/B 已确立、本片同样适用的约束:编辑锁令牌只存内存、拾取失败必须阻塞不得虚构 Z 值、`operationId` 固定不变、`revision-store` 不碰场景对象、写操作只经 `enqueueOperation` 入队、全部新文件 `.js` 后缀导入、`additionalProperties:true` 字段读取用 `as unknown as X` 两段式断言。本片额外约束:

1. **`facilityDraftPoints` 与 `draft` 严格分离**——与 CHANNEL 的 `channelDraftPoints` 同一套"绘制中 vs 待确认"边界:只有后者存在时 `feature-inspector` 才弹表单,否则用户每点一下地面就弹一次表单,体验不可用。
2. **FACILITY 折线坐标顺序即最终提交顺序,前端不做重排序/去重(双击确认时去掉双击手势本身产生的重复点除外)**——与 CHANNEL 同理,`finalizeChannelDraftPoints` 的去重逻辑可直接复用(抽取或拷贝,见"交给后续切片的契约")。

## 数据流

### FACILITY 创建(连续落点 + 双击结束,与 CHANNEL 完全同构)

```
用户选中"创建设施线"工具(setMode("create-facility"))
  → 点击画布(第 1 次)
    → pickGroundAtClientPoint(与 WAYPOINT/CHANNEL 共用的贴地拾取辅助函数)
      confident:false → setPickError("无法确定落点,请在点云密集处重试"),不追加点
      confident:true  → facilityDraftPoints 从 null 变为 [point1]
                        → SceneCanvas 渲染绘制中预览(1 个点时画小球占位,≥2 点时画折线)
  → 继续点击(第 2..N 次,同样走 pickGround 判定)
    → 每次成功追加到 facilityDraftPoints,预览折线实时更新
  → 双击(dblclick,浏览器先派发两次 click 再派发 dblclick)
    → finalizeDraftPoints(facilityDraftPoints):去掉最后一个双击重复点,
      剩余 < 2 → null;≥ 2 → 返回去重后的点数组
      结果为 null → setPickError("设施至少需要 2 个落点,已取消本次绘制"),
        清空 facilityDraftPoints,不产生 draft
      结果非 null → draft = { featureType: "FACILITY", featureId: uuid(), points: 结果 },
        清空 facilityDraftPoints
        → feature-inspector 打开 FacilityForm(facilityType 默认空、riskLevel 默认 LOW)
用户确认表单
  → buildCreateFacilityOperation(uuid(), draft.featureId, draft.points, values)
  → enqueueOperation(...)
```

### 取消绘制中的设施线

与 CHANNEL 完全一致:Escape 清空 `facilityDraftPoints`;切换工具模式复用"切换模式清空草稿"逻辑。

### FACILITY 编辑 / 删除

与 CHANNEL/DOCK 完全一致的模式:选中已有 FACILITY → `FacilityForm` 展示当前 `properties`(不支持编辑坐标)→ 确认 → `UPDATE_FEATURE`;删除 → 二次确认 → `DELETE_FEATURE`(复用通用 `buildDeleteFeatureOperation`)。

## 测试计划

- **单元测试**(纯函数,Vitest):
  - `buildCreateFacilityOperation`/`buildUpdateFacilityOperation`:payload 形状校验(geometry.type/coordinates 顺序、properties 含 `facilityType`/`riskLevel`)
  - `buildFacilityMarker`:折线端点坐标、选中态变色(镜像 `ChannelMarker.test.ts`)
- **组件测试**(Vitest + Testing Library):
  - `FacilityForm` 必填校验(`facilityType` 未选中时阻止提交)、`riskLevel` 默认值与切换
  - `FeatureInspectorPanel` 新增 FACILITY 分派用例(draft 是 FACILITY 时渲染 FacilityForm 而非其它)
  - **注意(M1-3B 既有的 jsdom 教训)**:需要"点击后立刻查询新渲染 DOM"的用例必须用 `fireEvent.click(...)`,不能用裸 `.click()`
- **集成/e2e**(Playwright,复用 `registerFixture` 夹具):
  - `MAP_EDITOR` 打开会话 → 选中"创建设施线" → 连续点击画布两个不同位置 → 双击结束 → 填写表单(`facilityType=STOP_LINE`, `riskLevel=LOW`)→ 确认 → 等待自动保存完成 → 刷新页面 → FACILITY 仍在
  - 双击结束时累计点数不足 2 个 → 显示阻塞提示,不产生表单/对象(复用 CHANNEL 的等价用例模式)

## 不在范围内

- ZONE 工具、关系连接工具——后续切片
- 折线锚点级编辑(插入/删除/拖动中间顶点)
- 设施自相交、最小长度、"设施与通道关系有效"质量校验——M2 `ValidationModule`
- 左侧图层栏——子阶段 B 收尾时一起做

## 交给后续切片的契约

- `finalizeChannelDraftPoints` 的去重逻辑在本片被 FACILITY 复用——这暴露了一个抽象机会:把"双击手势产生的多余落点"去重函数泛化为通用的 `finalizeLineStringDraftPoints(points)`,供 CHANNEL/FACILITY(以及未来任何 LineString 折线类对象)共用。本片是否动手抽取取决于实现时 CHANNEL 侧的现有测试是否会被波及;若抽取收益清晰且 CHANNEL 测试无需改动则抽取,否则拷贝一份保持 CHANNEL 稳定,把"抽取"作为 deferred 记录留给收尾。
- `FeatureInspectorPanel` 的"按 `featureType` 分派表单组件"模式继续扩展,ZONE 是下一个消费者。
