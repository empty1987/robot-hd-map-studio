# M0-6:点云流式 LOD(千万级点云支持) 设计规格

## 背景与目标

M0-4 落地的点云渲染管线是"手搭单层八叉树":`buildPointCloudOctree.ts` 硬性限制**最多 8 个叶子节点**、全部一次性 eager load 进内存、且主动关闭了库自带的 LOD 屏幕空间剔除(`minNodePixelSize = 0`)。这套实现只能撑住 M0 演示夹具级别的合成小点云(617 点),对着真实点云(千万级、整个园区完整地图)会在"分块超过 8 个"这一步直接抛异常,即使勉强绕过上限,也是"全部点一次性进内存、每帧全量绘制、零剔除"——不是性能下降,是崩溃。这在 `docs/implementation-status.md` 的 M0-4/M0-5 章节里已经被明确记录为"多层八叉树分组本身仍未实现,留给后续性能里程碑"。

M1-3 子阶段 A(编辑地基)已经完成并验证了完整的编辑协议闭环,但这一切都建立在一个撑不住真实数据规模的渲染地基之上。本里程碑的目标是把这块地基补齐:让 `studio-web` 能加载、流畅渲染**千万级**真实园区/校园级 LiDAR 点云。

**两阶段性能约束,硬件条件不同**:
- **转换阶段**(服务端 `asset-worker`):运行在服务端,不是边缘工控机,内存/CPU 预算相对宽松。
- **渲染阶段**(浏览器 `studio-web`):运行在实施笔记本/边缘工控机,这才是真正的性能瓶颈——必须靠流式加载 + LOD 剔除把"千万级点云"降到"任意时刻只有一个有限的可见点集在内存/显存里"。

**里程碑定位**:本里程碑不引入任何新的编辑/质量/发布能力,只是把 M0-4 已交付但不完整的只读 3D 浏览器渲染管线补到能支撑真实数据规模——因此归类为 **M0 补丁(M0-6)**,不占用 `docs/implementation-status.md` 里已经预留给"子阶段 B/C、M1-4"的编号,不违反 CLAUDE.md "M0→M1→M2→M3 严格递增"的里程碑顺序约束(它是在补 M0 自己的技术债,不是跳过 M1 去做 M2/M3 的事)。

## 范围边界

**做**:

- `asset-worker` 转换管线扩展:`parseAsciiPcd`(不变)→ PDAL 把点坐标转成 LAS → 官方 PotreeConverter(BSD-2-clause)把 LAS 转成 Potree 2.0 原生八叉树格式(`metadata.json`+`octree.bin`+`hierarchy.bin`)。
- PDAL + PotreeConverter 编译进 `asset-worker` 自己的 Docker 镜像(多阶段构建),不新增独立服务、不新增进程间通信协议——PDAL 本来就在 CLAUDE.md 的技术选型表里("点云资产 | S3/MinIO、PDAL/转换 Worker、任务队列"),这是第一次真正用上。
- 契约替换:`ChunkManifest`/`ChunkDescriptor` 整体替换为新的 `PointCloudManifest`(`potree: {metadataUri, octreeUri, hierarchyUri}` 三个短时预签名 URL,取代"扁平 chunk 列表 + 单级 LOD"模型)。
- `studio-api` 的 `ManifestController` 改造:对固定的 3 个对象键签发预签名 URL,取代"逐 chunk 重写 URI"的旧逻辑。
- 前端 `point-cloud-runtime` 切换到 `@pnext/three-loader` 的 `loading2` 原生流式加载器(`loadOctree()`),按相机距离/屏幕误差动态加载/卸载节点;用可注入的 `getUrl`/`xhrRequest` 钩子对接现有"短时预签名 URL"安全模型,不需要开放 MinIO 桶公共访问、不需要新增代理层。
- 重新启用 LOD 屏幕空间剔除(删除 `minNodePixelSize = 0` 的绕过,恢复库默认行为)。
- `StatusBar` 的加载进度指标从"区块加载:N/M"换成基于 `PointCloudOctree.progress`/`visibleNodes.length` 的"当前可见点数/节点数"类指标(旧指标假设"总共 N 个离散 chunk、加载完就是 100%",流式八叉树不满足这个前提)。
- 用开源数据集(OpenTopography,公共领域/CC BY 许可,网页框选裁剪下载 LAS)做真实千万级规模的人工验证,记录实际转换耗时、产物体积、浏览器渲染表现。

**不做**(推给后续里程碑或明确排除):

- 不做实时/流式数据摄取管线——扫描(LIO-SAM)产出完整文件后上传、服务端批处理,这本来就是现有 `processAsset` 的模型,本里程碑不改变这一点,"流式"只发生在浏览器读取已转换好的八叉树数据这一侧。
- 不引入新的独立微服务/容器——PDAL、PotreeConverter 都编译进 `asset-worker` 自己的镜像。
- 不保留旧 `ChunkManifest` 契约做双轨兼容——完全替换,M0 演示夹具也跟着切到新流程重新走一遍。
- 不追求转换阶段的极致内存优化——服务端硬件相对宽松,`lastile` 预分块(社区验证过的、能把内存从 15GB+ 降到 1GB 的缓解手段)先记录为已知选项,不作为本里程碑的强制实现;如果人工验证阶段真的观察到 OOM/超时,再引入。
- 不涉及 Lanelet2 构建、质量校验、发布审批——这些是 M2/M3 范围,本里程碑纯粹是渲染管线的技术债回填。
- 不做浏览器端的点云下采样/简化(比如前端自己做八叉树之外的额外压缩)——多分辨率 LOD 全部由 PotreeConverter 在转换阶段一次性产出,浏览器只负责按需读取。

## 架构

### 两阶段数据流

```
【转换阶段】asset-worker(服务端,非边缘工控机)
  原始 PCD 上传 → sha256 校验(不变)→ parseAsciiPcd 解析出 x/y/z(不变)
    → PDAL 转 LAS(新)
    → PotreeConverter 转八叉树(新,采样策略默认 random,可配置)
    → metadata.json + octree.bin + hierarchy.bin 整体上传 MinIO(同一前缀下)
    → 更新 PointCloudManifest,回调 studio-api(复用现有 updateAssetManifest 模式)

【渲染阶段】studio-web(浏览器,实施笔记本/边缘工控机 —— 真正的性能瓶颈)
  GET manifest → ManifestController 签发 3 个短时预签名 URL(metadataUri/octreeUri/hierarchyUri)
    → loadOctree(url, getUrl, xhrRequest) 从 loading2 加载器读取
    → getUrl 钩子把库内部请求的相对路径映射到对应的预签名 URL(不开放公共桶访问)
    → new PointCloudOctree(potree, geometry) 包装成可挂场景对象(与现有渲染循环兼容)
    → potree.updatePointClouds() 按相机距离/屏幕误差动态加载/卸载节点(SceneCanvas.tsx 每帧调用逻辑不变)
```

### 关键技术依据(均为调研阶段已核实,不是假设)

1. **PotreeConverter 2.0 只吃 LAS/LAZ**,不直接吃 PCD——需要 PDAL 做中间转换(`pdal translate input.pcd output.las`,单条命令)。我们的 PCD 只有 x/y/z 字段,是 PDAL PCD reader 支持得最好的最简单情况,风险低。
2. **`loading2` 的 `OctreeLoader` 接受可注入的 `getUrl: (url: string) => string | Promise<string>` 和 `xhrRequest` 钩子**(`loading/types.d.ts`),不是写死的路径拼接——这是保留"短时预签名 URL"安全模型、不需要开放公共桶访问的关键前提。
3. **`PointCloudOctree`(挂进场景的 Object3D 包装类)构造函数接受 `PCOGeometry = PointCloudOctreeGeometry | OctreeGeometry` 联合类型**(`types.d.ts`)——旧的手搭几何体和新的 `loading2` 原生几何体都能被同一个类包装,`SceneCanvas.tsx` 里"每帧调用 `potree.updatePointClouds()`、挂场景对象"这套渲染循环不需要改,只换"怎么构造这个几何体"这一步。
4. `HIERARCHY_FILE`/`OCTREE_FILE` 是单数常量(`load-octree.d.ts`),说明 Potree 2.0 格式固定是 3 个文件,"按层级分段"靠 HTTP Range 请求在同一文件内部取字节范围,不是拆成多个文件——S3/MinIO 预签名 URL 天然支持 Range 请求(Range 头不影响签名有效性),所以每个点云资产只需要 3 个预签名 URL。**此点为设计阶段基于类型声明的推断,需要在实现阶段用真实转换产物 + 真实网络请求日志验证一遍**,如果验证发现产物结构与推断不符(比如多段 octree 文件),需要相应调整 `PointCloudManifest.potree` 的字段形状。
5. PotreeConverter 许可证 **BSD 2-clause**,商用/内部集成均无障碍;v2 比 v1.7 快 10-50 倍,产出文件数从百万级降到 3 个,是专门为大规模点云设计的版本。

## 全局约束

1. **哈希链不变量不受影响**:`PointCloudAsset.sha256` 依然是对原始上传 PCD 文件的哈希,PotreeConverter 产物是从已通过校验的原始文件派生出的渲染数据,不改变"资产哈希链"这个事实来源——转换阶段的任何步骤都不允许绕过或替代 sha256 校验,校验必须在 PDAL/PotreeConverter 之前完成(现有顺序已经满足,不用调整)。
2. **短时会话级授权访问不变量必须保持**:`metadata.json`/`octree.bin`/`hierarchy.bin` 三个文件必须走预签名 URL 访问,不允许为了简化实现而开放 MinIO 桶的公共读权限。
3. **失败零副作用**:PDAL 或 PotreeConverter 进程非零退出码时,必须复用现有 `processAsset` 的"任何写入前的失败不产生半成品 manifest、不回调 studio-api"模式,不新增例外路径。
4. **不新增服务/进程间通信**:PDAL、PotreeConverter 都以子进程(`child_process.spawn`)方式在 `asset-worker` 自己的容器内调用,不引入队列、不引入新的 HTTP 端点、不新建独立容器。
5. **契约先行**:先扩展/替换 `packages/contracts/openapi/studio-api.yaml`,重新生成 TS/Java 类型,再改后端实现,再接前端——延续本仓库已有的开发顺序惯例。
6. **前端模块边界不变**:`point-cloud-runtime` 仍然是 manifest/块调度/LOD/射线拾取的唯一归属模块,`scene-renderer` 仍然不直接发起 HTTP 写操作——本里程碑只是替换 `point-cloud-runtime` 内部的实现细节,不改变 CLAUDE.md 定义的模块职责划分。

## 组件设计

### `services/asset-worker`

| 文件 | 改动 |
|---|---|
| `Dockerfile` | 改多阶段构建:新增编译阶段装 PDAL CLI + 源码编译 PotreeConverter(CMake);运行时镜像只拷贝编译产物,不带工具链 |
| `src/pcdToLas.ts`(新增) | 封装 `child_process.spawn` 调用 `pdal translate`,输入解析后的点坐标(或 parseAsciiPcd 已有的中间产物),输出临时 LAS 文件路径 |
| `src/convertToOctree.ts`(新增) | 封装 `child_process.spawn` 调用 PotreeConverter CLI,采样策略可配置(默认 `random`),输出目录(含 `metadata.json`/`octree.bin`/`hierarchy.bin`) |
| `src/chunking.ts` | 删除(整个"扁平网格分块"模型被替换) |
| `src/processAsset.ts` | 编排顺序改为:parseAsciiPcd → pcdToLas → convertToOctree → 上传 3 个产物文件到 MinIO → 写 `PointCloudManifest` → 回调 studio-api(现有失败即中止、零副作用的错误处理模式不变) |

### `services/studio-api`

| 文件 | 改动 |
|---|---|
| `packages/contracts/openapi/studio-api.yaml` | `ChunkManifest`/`ChunkDescriptor` 替换为 `PointCloudManifest`(`pointCloudAssetId`/`srid`/`origin`/`potree: {metadataUri, octreeUri, hierarchyUri}`/`trajectory`) |
| `ManifestController` | 从"逐 chunk 重写 URI"改为对 3 个固定对象键(`.../potree/metadata.json` 等)签发预签名 URL |

### `apps/studio-web`

| 文件 | 改动 |
|---|---|
| `point-cloud-runtime/buildPointCloudOctree.ts` | 删除 |
| `point-cloud-runtime/octreeAdapter.ts`(`planOctree`) | 删除 |
| `point-cloud-runtime/chunkLoader.ts` | 删除 |
| `point-cloud-runtime/loadingStatsStore.ts` | 删除 |
| `point-cloud-runtime/loadStreamingOctree.ts`(新增,替代 `loadPointCloudOctree.ts`) | 调用 `loading2` 的 `loadOctree(url, getUrl, xhrRequest)`,包装成 `PointCloudOctree`;`getUrl` 实现把库请求的相对路径映射到 `PointCloudManifest.potree` 里对应的预签名 URL |
| `scene-renderer/SceneCanvas.tsx` | 渲染循环(`potree.updatePointClouds()`)不变;删除 `minNodePixelSize = 0` 覆盖,恢复库默认 LOD 剔除行为;加载进度改读 `PointCloudOctree.progress`/`visibleNodes.length` |
| `scene-renderer/StatusBar.tsx` | "区块加载:N/M" 换成基于可见点数/节点数的进度展示 |

## 测试计划

- **单元测试**:`pcdToLas.ts`/`convertToOctree.ts` 用 mock `child_process.spawn` 验证命令行参数拼装正确;`getUrl` 路径解析函数是纯函数,直接单测覆盖三种文件名的映射。
- **契约层**:新 `PointCloudManifest` schema 重新生成 TS/Java 类型;`GeneratedContractsSmokeTest` 补断言;`ManifestController` 补集成测试验证正确签出 3 个预签名 URL。
- **CI 冒烟测试**:M0 现有的 617 点合成夹具继续走新管线(验证"链路没断",PDAL+PotreeConverter 处理极小点云也能正确产出 3 个文件),但点数太少验证不了真正的多级 LOD。
- **真实千万级验证(人工执行,不进 CI 自动化)**:产物文件可能到几百 MB~几个 GB,不适合提交进 git 或每次 CI 跑。做法仿照 M0-5"协调者亲自执行 docker compose 整栈冒烟"的先例:写一份手动验证 runbook——从 OpenTopography 裁剪下载一份约 1km² 的真实 LAS 点云(公共领域/CC BY 许可,预计千万级点)→ 完整跑一遍新的 `processAsset` 流程,记录实际转换耗时/内存占用/产物体积 → 在真实浏览器里验证能流畅平移缩放、内存不爆(WebGL 依赖,和 `SceneCanvas.tsx` 现有"不写 Vitest 组件测试"的约定一致,只能人工/e2e 验证)→ 结果写进 `docs/implementation-status.md`。这是本里程碑最终要证明的东西,自动化测试证明不了,必须真机验证。

## 交给后续里程碑的契约

- `PointCloudManifest.potree.{metadataUri, octreeUri, hierarchyUri}` 是后续任何需要读取点云渲染数据的场景(比如 M2 `ValidationModule` 如果需要在服务端做空间校验)的稳定接口——不应该绕过这三个字段自己拼 MinIO 路径。
- `getUrl`/`xhrRequest` 注入模式(把库内部的相对路径请求映射到短时预签名 URL)是"库原生加载器 + 我们自己的鉴权模型"这类集成场景的复用模式,后续如果引入其他需要流式加载大文件的能力(比如更大的轨迹数据、点云差异可视化),可以参考同一套接入方式,不需要重新设计。
- `asset-worker` 容器内编译 PDAL/PotreeConverter 这套多阶段构建 Dockerfile 模式,是 M2 `lanelet2-builder`(封装 C++/Python 工具的独立容器)启动时可以直接参考的先例——虽然 `lanelet2-builder` 是独立服务而不是并进已有服务,但"多阶段构建、只拷贝编译产物到运行时镜像"这个手法是通用的。
