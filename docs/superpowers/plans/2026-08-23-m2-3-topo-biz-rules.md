# M2-3:TOPO/BIZ 校验规则 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 map-worker 的 TOPO-2xx(拓扑)与 BIZ-3xx(业务安全)校验规则,使 M2 退出条件"通道断连、禁行冲突、坐标错误均能被阻断并精确定位"在规则层落地;并清理 M2-2 终审遗留的 3 个 MEDIUM(traceId 透传闭环、featureId 类型对称、TX2 兜底)。

**Architecture:** 沿用 M2-2 已建立的 map-worker(Python/FastAPI/shapely)无状态架构与"runner 顺序拼接各层规则 issues"模式。TOPO/BIZ 是 runner 在 INPUT/GEO 之后追加的两层规则,不触碰契约形状(`MapWorkerRequest`/`MapWorkerResponse` 不变)。M2-2 遗留清理作为前置任务,在规则层扩展前先补齐 traceId 读取与 featureId 类型对称,避免新规则产出的 issues 触发既有缺口。

**Tech Stack:** Python 3.11 + FastAPI + pydantic + shapely + pytest(map-worker);Spring Boot 3.3.4 / Java 21 + JUnit 5 + Mockito(studio-api)。

**Spec:** [docs/superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md](../../superpowers/specs/2026-08-23-m2-quality-lanelet2-design.md)(第 164-188 行 TOPO-2xx 与 BIZ-3xx 规则定义,第 92-99 行全局约束,第 209-237 行拓扑缝合——M2-3 只做校验侧 TOPO-201 端点连通性判定,缝合本身是 M2-5)

## Global Constraints

下列约束逐字摘自设计规格"全局约束"节与 CLAUDE.md 不变量,每个任务隐含遵守:

1. **`coordinates.py` 是 lat/lon 反算的唯一实现**——M2-3 不涉及坐标反算(TOPO/BIZ 用 XY 投影坐标),不重新实现坐标逻辑。
2. **端点容差是单一常量,校验与构建共用**——TOPO-201("这两个端点算相连")必须复用 `config.py` 的 `ENDPOINT_TOLERANCE_M`(默认 0.5m),与 M2-5 的 `stitching.py` 共用同一判据;不得在规则函数内另写阈值。
3. **`ValidationRun` 只能指向不可变快照**——M2-3 不改快照冻结逻辑,TOPO/BIZ 规则读的是 `snapshot_content`(已冻结的不可变 JSON)。
4. **规则阈值全部可配置**,默认值集中在 `config.py`,不硬编码在规则函数体内。
5. **规则集版本号** `2026.1` 不变(M2-3 是同一规则集内的规则补全,不升级版本)。
6. **前端不改校验结论**——M2-3 不涉及前端(前端 `validation-panel` 是 M2-4)。
7. **哈希链完整性**——M2-3 不触碰哈希链(TOPO/BIZ 规则只产 issues,不改 snapshot/manifest)。
8. **两种 FAILED 语义**:`FAILED`=系统故障(worker 崩溃/超时),`BLOCKED`=业务结论(存在 BLOCKING issue)。TOPO/BIZ 规则产出的全部是 BLOCKING(规格第 164/176 行),worker 正常返回它们 → `BLOCKED`,不产生 `FAILED`。
9. **worker 无状态、不连库**——TOPO/BIZ 规则的输入全部来自 `snapshot_content` + `point_cloud_meta`,不得引入任何持久化或回查 studio-api。
10. **traceId 透传**——M2-2 遗留 M1:map-worker `/internal/validate` 端点必须注入 `Request`、读 `X-Trace-Id` 头、记日志(约束 10 半实现,本计划 Task 1 闭环)。
11. **内部契约非 openapi 生成**——`MapWorkerResponse` Java record 与 Python pydantic 模型各自手写,字段对齐 camelCase。

**已确认的字符串字面量**(与契约/前端/后端三处交叉核对一致,规则代码必须用这些确切值):

| featureType | geometry.type | 子类型字段 | 枚举值 |
|---|---|---|---|
| `CHANNEL` | `LineString` | `direction` | `FORWARD`/`BIDIRECTIONAL` |
| `ZONE` | `Polygon` | `zoneType` | `NO_GO_ZONE`/`SPEED_ZONE`/`SLOW_ZONE`/`GEOFENCE` |
| `DOCK` | `Point` | `dockType` | `CHARGING`/`PARKING`(无 `CHARGING_DOCK`) |
| `WAYPOINT` | `Point` | `taskType` | `PATROL_POINT`/`PHOTO_POINT`/`GATE_POINT` |
| `FACILITY` | `LineString` | `facilityType` | `STOP_LINE`/`SPEED_BUMP`/`GATE_LINE` |

- CHANNEL 限速字段:`speedLimitKph`(number);DOCK 定位锚点字段:`isLocalizationAnchor`(boolean,可选但前端始终写入)。
- 快照 `relations` 数组结构:`{id, relationType, fromFeatureId, toFeatureId}`,`relationType` ∈ `CONNECTS`/`BELONGS_TO`/`APPLIES_RULE`/`ASSOCIATED_TASK`。M2-3 TOPO 规则**只看 features 几何**,不消费 relations(见 Task 4 设计说明)。
- feature id 在真实草稿中由前端 `crypto.randomUUID()` 生成,是 UUID 格式字符串;契约 `featureId: string format:uuid`。

**M2-2 终审遗留 3 MEDIUM 处置**(终审明确裁定纳入 M2-3 收尾):
- M1:map-worker 端不读 `X-Trace-Id`(约束 10 半实现)→ Task 1 修。
- M2:`MapWorkerResponse.Issue.featureId` Java UUID vs Python str 不对称 → Task 1 修(经裁决修订:保持 UUID 不变,改为补 `MapWorkerClient` 反序列化异常 catch + Issue 注释 + 守卫测试,见 Task 1 决策说明)。
- M3:TX2 自身失败致 run 卡 RUNNING + RUNNING 超时清理 → Task 1 修兜底 try/catch;RUNNING 超时清理**不引入后台定时扫描**(约束:Explore 实测校验是单次同步 HTTP 返回终态,run 几乎不卡 RUNNING,YAGNI),仅留 TODO。

---

## 文件结构

M2-3 触碰的文件(全部在 `services/map-worker` 与 `services/studio-api`):

```
services/map-worker/
  app/
    config.py              # Modify:补 TOPO-203/204 距离阈值 + BIZ-303 限速上限(Task 3)
    geometry.py             # Modify:补端点提取/端点距离/点到线最近距离/相交判定(Task 2)
    main.py                 # Modify:validate 端点注入 Request 读 X-Trace-Id(Task 1, M1 清理)
    models.py               # 不改(featureId 侧 Python 已是 str | None,对称性在 Java 侧修)
    validation/
      runner.py             # Modify:追加 run_topology_rules + run_business_rules 调用(Task 6)
      rules_topology.py     # Create:TOPO-2xx(Task 4)
      rules_business.py     # Create:BIZ-3xx(Task 5)
      result.py             # 不改(by_layer 已预留 TOPO/BIZ 键)
  tests/
    test_geometry.py        # Modify:补拓扑工具测试(Task 2)
    test_rules_topology.py  # Create:TOPO-2xx 测试(Task 4)
    test_rules_business.py  # Create:BIZ-3xx 测试(Task 5)
    test_runner.py          # Modify:补 TOPO/BIZ 端到端聚合测试(Task 6)
    test_api.py             # Modify:补 X-Trace-Id 日志测试(Task 1, M1 清理)

services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/
  MapWorkerResponse.java    # Modify:Issue 加注释(固化为合法 UUID 的设计意图)(Task 1, M2 清理)
  MapWorkerClient.java      # Modify:补反序列化异常 catch → MapWorkerCallException(Task 1, M2 清理)
  ValidationService.java    # Modify:runToCompletion TX2 兜底 try/catch(Task 1, M3 清理)

services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/
  ValidationApiIntegrationTest.java  # Modify:退出条件三类问题集成测试(Task 7)
  MapWorkerClientTest.java           # Modify:反序列化守卫测试(Task 1, M2 清理)
  ValidationServiceTest.java         # Create 或 Modify:TX2 兜底测试(Task 1, M3 清理)

docs/
  implementation-status.md  # Modify:M2-3 完成记录(Task 8)
  db/                       # 不改(M2-3 无新表,V4 已含 validation_issue)
```

---

### Task 1: M2-2 遗留清理(traceId 闭环 + featureId 对称 + TX2 兜底)

**Files:**
- Modify: `services/map-worker/app/main.py`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerResponse.java`(Issue 加注释)
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerClient.java`(补反序列化异常 catch)
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`(TX2 兜底 try/catch)
- Test: `services/map-worker/tests/test_api.py`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/MapWorkerClientTest.java`(反序列化守卫)
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java`(TX2 兜底)

**Interfaces:**
- Consumes: `MapWorkerClient.validate` 已发 `X-Trace-Id`(M2-2 完成);`MapWorkerResponse.Issue.featureId` 当前是 `UUID`;`ValidationService.finalizeAsFailed`/`finalizeValidationRun` 用 `txTemplate.execute`。
- Produces: map-worker 端点注入 `Request` 读 `X-Trace-Id` 记日志(约束 10 闭环);`MapWorkerClient` 补反序列化异常 catch → `MapWorkerCallException`(消除"畸形响应静默逃逸到上层 catch(Exception)"的隐式路径);TX2 写入失败有兜底日志。

**决策说明(M2 清理方向,经 controller 裁决修订):** 保持 `MapWorkerResponse.Issue.featureId` 与 `ValidationIssueEntity.featureId` 为 `UUID` **不变**。核查发现 V4 迁移 `feature_id UUID`(列是 UUID 类型,非此前假设的"可空字符串"),entity/record/DB 列三者类型一致;真实数据 feature id 由前端 `crypto.randomUUID()` 生成、worker 原样取自快照,全程合法 UUID。放宽为 String 需追加 V5 迁移改列类型,扩大 schema 影响面而收益不抵风险(KISS,不动已冻结 schema)。

M2 终审的"UUID vs str 不对称"实为代码味道而非 bug:Jackson 把 worker JSON 字符串解析为 record 的 UUID 字段,非 UUID 值会抛 `RestClientException`。但现状 `MapWorkerClient.validate` 只 catch 了 `HttpServerErrorException`/`HttpClientErrorException`/`ResourceAccessException`,**未 catch `RestClientException`**——反序列化失败会逃逸到 `runToCompletion` 第三 catch(Exception)→ FAILED,能工作但路径隐晦。本任务 M2 清理改为:**(1)** 在 `MapWorkerClient.validate` 补 `catch (RestClientException e)` → `MapWorkerCallException`,使"worker 返回畸形响应→FAILED"走显式转译路径;**(2)** `MapWorkerClientTest` 加守卫测试:mock RestClient 返回含非 UUID featureId 的 JSON body → 断言抛 `MapWorkerCallException`(M2-2 未覆盖此精确场景);**(3)** `MapWorkerResponse.Issue` 加注释固化"featureId 必须合法 UUID,非 UUID 由 Jackson 拒绝→FAILED"设计意图。外部契约 `featureId: string format:uuid` 不变。

**决策说明(M3 RUNNING 超时清理):** Explore 实测 `POST /validate` 在单次同步 HTTP 内串联 `startValidation`(TX1)+ `runToCompletion`(TX2),返回终态,前端不轮询。run 卡 RUNNING 的唯一窗口是 TX2 自身失败(DB 提交瞬间故障),属边缘情况。本任务只加兜底 try/catch 记日志,不引入后台定时扫描(YAGNI:同步链路下 RUNNING 超时清理收益极低,且引入 `@Scheduled` 会增加运维面与测试复杂度)。在 `ValidationService` 留 `// TODO(M2+): 若引入异步校验则补 RUNNING 超时清理` 注释。

- [ ] **Step 1: map-worker 端点注入 Request 读 X-Trace-Id(RED)**

写失败测试 `services/map-worker/tests/test_api.py`:

```python
def test_validate_endpoint_logs_trace_id(caplog):
    """约束 10:worker 端读 X-Trace-Id 记日志,可关联 studio-api 侧链路。"""
    from app.main import create_app
    from fastapi.testclient import TestClient
    import logging

    app = create_app()
    client = TestClient(app)
    snap = json.dumps({
        "schemaVersion": "1.0", "revisionId": "r1",
        "source": {"pointCloudAssetId": "a", "pointCloudSha256": "abc",
                   "srid": 4547, "origin": {"x": 0, "y": 0, "z": 0}},
        "features": [], "relations": [],
    }, sort_keys=True)
    meta = {"srid": 4547, "origin": {"x": 0, "y": 0, "z": 0},
            "sha256": "abc", "boundingBox": {"minX": -1, "minY": -1, "minZ": 0, "maxX": 1, "maxY": 1, "maxZ": 1}}
    with caplog.at_level(logging.INFO, logger="map-worker"):
        resp = client.post("/internal/validate",
                           json={"snapshotId": "s1", "snapshotContent": snap, "pointCloudMeta": meta},
                           headers={"X-Trace-Id": "trace-abc-123"})
    assert resp.status_code == 200
    assert any("trace-abc-123" in r.getMessage() for r in caplog.records)
```

Run: `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/test_api.py::test_validate_endpoint_logs_trace_id -v`
Expected: FAIL(当前端点签名是 `async def validate(req: ValidateRequest)`,无 Request 参数,不读头)

- [ ] **Step 2: 端点注入 Request 读头记日志(GREEN)**

修改 `services/map-worker/app/main.py` 的 `validate`:

```python
@app.post("/internal/validate", response_model=ValidateResponse)
async def validate(request: Request, req: ValidateRequest) -> ValidateResponse:
    # 约束 10:读 X-Trace-Id 关联 studio-api 侧链路(Java 端 MapWorkerClient 发送)
    trace_id = request.headers.get("x-trace-id", "unknown")
    logger.info("校验请求 snapshotId=%s traceId=%s", req.snapshot_id, trace_id)
    return run_validation(req.snapshot_content, req.point_cloud_meta)
```

Run: 同上
Expected: PASS

- [ ] **Step 3: 反序列化异常转译守卫(RED)**

写失败测试(在 `MapWorkerClientTest` 加用例,与现有 4 个用例同风格,用 `MockRestServiceServer` 返回 2xx 但 body 畸形):

```java
@Test
void validate_mapsMalformedBodyToCallException() {
    // M2 清理守卫:worker 返回 2xx 但 featureId 非 UUID → Jackson 反序列化失败
    // → 应转译为 MapWorkerCallException(→ 终态 FAILED,不静默逃逸到上层 catch(Exception))
    server.expect(requestTo("http://map-worker/internal/validate"))
            .andRespond(withSuccess(
                    "{\"issues\":[{\"code\":\"TOPO-201\",\"severity\":\"BLOCKING\","
                    + "\"message\":\"断连\",\"featureId\":\"not-a-uuid\","
                    + "\"anchor\":{\"x\":1,\"y\":2,\"z\":3}}],"
                    + "\"summary\":{\"blockingCount\":1,\"warningCount\":0,\"byLayer\":{\"TOPO\":1}}}",
                    MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.validate(sampleRequest()))
            .isInstanceOf(MapWorkerCallException.class);
}
```

Run: `mvn -f services/studio-api/pom.xml test -Dtest=MapWorkerClientTest#validate_mapsMalformedBodyToCallException`
Expected: FAIL(现状未 catch 反序列化异常,Jackson 抛 `HttpMessageNotReadableException` 或同族,非 `MapWorkerCallException`)

- [ ] **Step 4: MapWorkerClient 补反序列化异常转译 + Issue 注释(GREEN)**

在 `MapWorkerClient.validate` 现有两个 catch 之后追加反序列化异常 catch。先跑 Step 3 测试观察实际抛出的异常类型,据此确定 catch 子句——不同 Spring 版本可能是 `HttpMessageNotReadableException` 或其父类 `HttpMessageConversionException`,catch 能覆盖实际异常的最具体类型即可:

```java
} catch (org.springframework.http.converter.HttpMessageNotReadableException e) {
    // 反序列化失败(worker 返回 2xx 但 body 畸形,如 featureId 非 UUID)→ MapWorkerCallException
    // M2 清理:使"畸形响应→FAILED"走显式转译,而非依赖 ValidationService 第三层 catch(Exception)
    log.warn("map-worker 响应反序列化失败 traceId={}", header, e);
    throw new MapWorkerCallException("map-worker 响应不可读", e);
}
```

catch 顺序注意:`HttpServerErrorException`/`HttpClientErrorException`(各自单独 catch)+ `ResourceAccessException` 在前,反序列化异常 catch 在后(它们不重叠,后者是 `NestedRuntimeException` 体系,非 `RestClientException` 子类)。若实测发现实际异常是 `RestClientException` 同族,则改 catch 该类型——关键是让守卫测试转 GREEN。

在 `MapWorkerResponse.Issue` 加注释固化设计意图(决策说明第 3 点):
```java
public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {
    // featureId 必须是合法 UUID 字符串(worker 取自快照 feature id,前端 crypto.randomUUID 生成);
    // 非 UUID 会被 Jackson 解析拒绝 → MapWorkerCallException → ValidationRun FAILED(有意兜底)。
}
```

类型保持 `UUID` 不变(`ValidationIssueEntity.featureId`、V4 列 `feature_id UUID` 均不动)。`ValidationService.toEntity` 的 `e.setFeatureId(i.featureId())` 无需改(UUID→UUID)。

Run: Step 3 守卫测试 + 全量 `mvn -f services/studio-api/pom.xml test`
Expected: PASS(守卫测试 GREEN,128+ 用例无回归)

- [ ] **Step 5: TX2 兜底 try/catch(RED)**

`finalizeValidationRun`/`finalizeAsFailed` 当前用 `txTemplate.execute`。若 TX2 提交失败,异常逃逸,run 卡 RUNNING。加兜底测试:

```java
@Test
void tx2FailureDoesNotLeaveRunInRunning() {
    // 模拟 TX2 提交失败:txTemplate.execute 抛异常时,run 不得永久卡 RUNNING
    // 用 spy/stub 让 txTemplate 抛,断言至少记了 warn 日志(不抛逃逸)
    // 或:断言 run 最终 status != RUNNING(兜底路径写 FAILED 或保留 RUNNING 但有日志)
}
```

(此测试较难精确构造,可降级为:在 `runToCompletion` 最外层加 try/catch,catch 内 log.error + rethrow,测试断言不抛未捕获异常即可。若精确构造 TX2 失败成本过高,Step 5 可只做实现+代码审查,测试降级。)

Run: `mvn -f services/studio-api/pom.xml test -Dtest=ValidationServiceTest`
Expected: FAIL(测试先写,实现未加兜底)

- [ ] **Step 6: TX2 兜底实现(GREEN)**

在 `ValidationService.runToCompletion` 最外层加兜底:

```java
public ValidationRun runToCompletion(UUID runId) {
    try {
        // ... 现有 buildWorkerRequest + worker 调用 + finalize 逻辑 ...
    } catch (Exception e) {
        // M2-2 遗留 M3:TX2 自身失败(runToCompletion 内部 finalize 抛)兜底
        // 同步链路下 run 几乎不卡 RUNNING(单次 HTTP 返回终态),此 catch 是最后防线
        // TODO(M2+): 若引入异步校验则补 RUNNING 超时清理(@Scheduled 扫描超时 RUNNING)
        log.error("校验运行异常 runId={}", runId, e);
        throw e;  // 让 Controller 的全局异常处理器映射为 500,不静默吞
    }
}
```

注意:`finalizeAsFailed` 已捕获 worker 调用失败;此 catch 兜的是 `finalizeAsFailed`/`finalizeValidationRun` 自身(TX2)抛异常的情况。

Run: 全量 `mvn -f services/studio-api/pom.xml test`
Expected: PASS,128+ 用例无回归

- [ ] **Step 7: Commit**

```bash
git add services/map-worker/app/main.py services/map-worker/tests/test_api.py \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/MapWorkerResponse.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java \
  services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationIssueEntity.java \
  services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java
git commit -m "fix(map-worker,studio-api): M2-2 遗留清理(traceId 闭环+featureId 对称+TX2 兜底)"
```

---

### Task 2: geometry.py 拓扑/相交工具扩展

**Files:**
- Modify: `services/map-worker/app/geometry.py`
- Test: `services/map-worker/tests/test_geometry.py`

**Interfaces:**
- Consumes: `points_of`、`feature_centroid`、`segment_midpoint`(M2-2 已有,本任务复用);`shapely.geometry.LineString`/`Polygon`(已引入)。
- Produces: `channel_endpoints(feature)`、`endpoint_distance(a, b)`、`nearest_channel_distance(point, channels)`、`segment_intersects_zone(channel_coords, zone_ring)` —— Task 4/5 复用。

**说明:** TOPO-201(端点连通性)、TOPO-202(孤立通道)、TOPO-203/204(到通道距离)、BIZ-304(通道穿过禁行区)需要的几何判定在 M2-2 的 `geometry.py` 里没有,本任务补齐纯函数。Z 维不参与拓扑/相交判定(shapely 二维 XY),与 M2-2 既有函数风格一致。

- [ ] **Step 1: 写失败测试(RED)**

在 `services/map-worker/tests/test_geometry.py` 追加:

```python
from app.geometry import (
    channel_endpoints, endpoint_distance, nearest_channel_distance,
    segment_intersects_zone,
)
from app.features import ParsedFeature


def test_channel_endpoints_returns_first_and_last():
    ch = ParsedFeature("f1", "CHANNEL", "LineString",
                      [[0, 0, 0], [5, 5, 0], [10, 0, 0]], {})
    first, last = channel_endpoints(ch)
    assert first == (0, 0, 0)
    assert last == (10, 0, 0)


def test_endpoint_distance_xy():
    assert endpoint_distance((0, 0, 0), (3, 4, 0)) == 5.0  # 3-4-5


def test_nearest_channel_distance_point_on_line():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]], {})
    d = nearest_channel_distance((5, 0, 0), [ch])
    assert d == 0.0


def test_nearest_channel_distance_point_off_line():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]], {})
    d = nearest_channel_distance((5, 3, 0), [ch])
    assert d == 3.0


def test_nearest_channel_distance_no_channels():
    assert nearest_channel_distance((5, 5, 0), []) == float("inf")


def test_segment_intersects_zone_crossing():
    ch_coords = [[0, -5, 0], [0, 5, 0]]  # 穿过正方形禁行区
    zone_ring = [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]
    assert segment_intersects_zone(ch_coords, zone_ring) is True


def test_segment_intersects_zone_outside():
    ch_coords = [[10, 10, 0], [20, 10, 0]]  # 在禁行区外
    zone_ring = [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]
    assert segment_intersects_zone(ch_coords, zone_ring) is False
```

Run: `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/test_geometry.py -v`
Expected: FAIL(函数未定义)

- [ ] **Step 2: 实现工具函数(GREEN)**

在 `services/map-worker/app/geometry.py` 追加:

```python
def channel_endpoints(feature: ParsedFeature) -> tuple[tuple, tuple]:
    """取 CHANNEL(或任意 LineString)的首尾端点。顶点不足时返回同一点。"""
    pts = points_of(feature)
    if len(pts) < 2:
        p = tuple(pts[0]) if pts else (0.0, 0.0, 0.0)
        return (p, p)
    return (tuple(pts[0]), tuple(pts[-1]))


def endpoint_distance(a: tuple, b: tuple) -> float:
    """两端点 XY 距离(Z 不参与拓扑判定)。"""
    return math.hypot(b[0] - a[0], b[1] - a[1])


def nearest_channel_distance(point: tuple, channels: list) -> float:
    """点到最近 CHANNEL 的 XY 距离(点到线段最短距离)。无通道返回 inf。"""
    if not channels:
        return float("inf")
    px, py = point[0], point[1]
    min_d = float("inf")
    for ch in channels:
        coords = points_of(ch)
        if len(coords) < 2:
            continue
        line = LineString([_xy(c) for c in coords])
        d = line.distance(Point(px, py))  # shapely 点到线距离
        if d < min_d:
            min_d = d
    return min_d


def segment_intersects_zone(channel_coords: list, zone_ring: list) -> bool:
    """CHANNEL 折线是否与 ZONE 多边形相交(几何相交判定,BIZ-304 用)。"""
    if len(channel_coords) < 2 or len(zone_ring) < 4:
        return False
    line = LineString([_xy(c) for c in channel_coords])
    # zone_ring 含闭合末点,shapely 自动闭合,去末点避免重复
    ring = zone_ring[:-1] if zone_ring[0] == zone_ring[-1] else zone_ring
    poly = Polygon([_xy(c) for c in ring])
    return line.intersects(poly)
```

需在文件头补 `from shapely.geometry import Point`(LineString/Polygon 已有)。

Run: 同 Step 1
Expected: PASS

- [ ] **Step 3: Commit**

```bash
git add services/map-worker/app/geometry.py services/map-worker/tests/test_geometry.py
git commit -m "feat(map-worker): geometry 拓扑/相交工具(端点提取/端点距离/点到线距离/相交判定)"
```

---

### Task 3: config.py 阈值补充

**Files:**
- Modify: `services/map-worker/app/config.py`

**Interfaces:**
- Produces: `WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M`(默认 3.0)、`DOCK_TO_CHANNEL_MAX_DISTANCE_M`(默认 3.0)、`CHANNEL_SPEED_LIMIT_MAX_KPH`(默认 18.0,基于低速保安机器人最高 5 m/s)、`CHANNEL_SPEED_LIMIT_MIN_KPH`(默认 0)。

**说明:** 规格第 203/211 行 TOPO-203/204 默认 3.0m;BIZ-303 `0 < v ≤ 上限`,上限基于用户确认的机器人最高速度 5 m/s = 18 km/h。`ENDPOINT_TOLERANCE_M`(0.5m)已存在,Task 4 复用。

- [ ] **Step 1: 补阈值**

在 `services/map-worker/app/config.py` 追加:

```python
# TOPO-203/204:任务点/停靠点到最近通道的最大距离(规格默认 3.0m)
WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M = float(os.environ.get("MAP_WORKER_WAYPOINT_CHANNEL_DIST", "3.0"))
DOCK_TO_CHANNEL_MAX_DISTANCE_M = float(os.environ.get("MAP_WORKER_DOCK_CHANNEL_DIST", "3.0"))

# BIZ-303:CHANNEL 限速合法范围 0 < v ≤ 上限。
# 上限基于低速保安机器人最高速度 5 m/s(=18 km/h),地图限速不得超过机器人能跑的速度。
# 待产品最终确认;规则逻辑与阈值无关,改此值即可。
CHANNEL_SPEED_LIMIT_MAX_KPH = float(os.environ.get("MAP_WORKER_CHANNEL_SPEED_MAX_KPH", "18.0"))
CHANNEL_SPEED_LIMIT_MIN_KPH = 0.0  # 规格写死 0 < v,下限固定为 0(不含)
```

- [ ] **Step 2: Commit**

```bash
git add services/map-worker/app/config.py
git commit -m "feat(map-worker): config 补 TOPO 距离阈值 + BIZ 限速上限(5m/s 机器人)"
```

---

### Task 4: rules_topology.py TOPO-2xx

**Files:**
- Create: `services/map-worker/app/validation/rules_topology.py`
- Test: `services/map-worker/tests/test_rules_topology.py`

**Interfaces:**
- Consumes: `ParsedFeature`、`points_of`、`channel_endpoints`、`endpoint_distance`、`nearest_channel_distance`、`feature_centroid`、`segment_midpoint`(M2-2 + Task 2)、`config.ENDPOINT_TOLERANCE_M`/`WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M`/`DOCK_TO_CHANNEL_MAX_DISTANCE_M`。
- Produces: `run_topology_rules(features: list[ParsedFeature]) -> list[Issue]`,签名风格与 `run_input_rules`/`run_geometry_rules` 一致。

**规则定义(规格第 164-173 行,全部 BLOCKING):**

| Code | 规则 | 锚点 |
|---|---|---|
| TOPO-201 | 通道端点连通性:端点在容差(`ENDPOINT_TOLERANCE_M`)内应视为相连,孤立端点报问题 | 断开处两端点中点 |
| TOPO-202 | 孤立通道:不与任何其他通道相连 | 通道几何中心 |
| TOPO-203 | WAYPOINT 到最近通道距离 ≤ `WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M` | 任务点坐标 |
| TOPO-204 | DOCK 到最近通道距离 ≤ `DOCK_TO_CHANNEL_MAX_DISTANCE_M` | 停靠点坐标 |

**TOPO-201 算法(校验侧,非缝合):** 收集所有 CHANNEL 的端点,对每个端点检查是否在容差内有其他端点(来自不同 CHANNEL)与之配对。若一个 CHANNEL 的某个端点在容差内找不到任何其他 CHANNEL 的端点,该端点"孤立",报 TOPO-201。锚点取该孤立端点与最近的其他端点(若存在)的中点,否则取端点本身。**注意:这与 M2-5 的 `stitching.py`(实际合并 node)不同——TOPO-201 只判定"应相连而未在容差内",是校验;缝合是构建。两者共用 `ENDPOINT_TOLERANCE_M`(约束 2)。**

**设计说明(不消费 relations):** 规格第 164-173 行的 TOPO 规则全部基于几何(端点坐标、点到线距离),不依赖 `relations` 数组的 `relationType`。理由:(a)TOPO-201/202 是几何连通性判定,relations 的 `CONNECTS` 是用户显式标注的关系,语义不同(用户可能标了 CONNECTS 但几何上端点不相近,那是另一类问题);(b)M2-3 的目标是退出条件"通道断连能被阻断",几何判定即可覆盖;(c)消费 relations 会引入"用户标注 vs 几何实际"的矛盾判定,复杂度高,MVP 阶段 YAGNI。快照里 relations 数据 M2-5 缝合时可消费,但校验侧 M2-3 只看几何。

- [ ] **Step 1: 写失败测试(RED)**

创建 `services/map-worker/tests/test_rules_topology.py`:

```python
"""TOPO-2xx 规则测试(规格第 164-173 行)。"""
from app.features import ParsedFeature
from app.validation.rules_topology import run_topology_rules
from app.validation.result import Severity


def _channel(fid, coords):
    return ParsedFeature(fid, "CHANNEL", "LineString", coords, {})


def _waypoint(fid, coord):
    return ParsedFeature(fid, "WAYPOINT", "Point", [coord], {})


def _dock(fid, coord, anchor=False):
    props = {"isLocalizationAnchor": anchor}
    return ParsedFeature(fid, "DOCK", "Point", [coord], props)


def test_topo_201_connected_endpoints_no_issue():
    # 两条通道端点在容差(0.5m)内,应相连,无问题
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[5.1, 0.1, 0], [10, 0, 0]])  # 端点距 c1 末点 < 0.5m
    assert not any(i.code == "TOPO-201" for i in run_topology_rules([a, b]))


def test_topo_201_isolated_endpoint_reported():
    # 两条通道端点相距很远,c1 末点孤立
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[100, 100, 0], [110, 100, 0]])
    issues = run_topology_rules([a, b])
    topo201 = [i for i in issues if i.code == "TOPO-201"]
    assert len(topo201) >= 1
    assert all(i.severity == Severity.BLOCKING for i in topo201)
    assert all(i.feature_id is not None for i in topo201)  # 带所属通道 featureId


def test_topo_201_anchor_is_endpoint_midpoint():
    # 孤立端点锚点取该端点与最近其他端点的中点(近似)
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])  # 末点 (5,0,0)
    b = _channel("c2", [[100, 0, 0], [110, 0, 0]])  # 首点 (100,0,0),距 c1 末点 95m
    issues = run_topology_rules([a, b])
    topo201 = [i for i in issues if i.code == "TOPO-201"]
    assert len(topo201) >= 1
    # c1 末点 (5,0,0) 与 c2 首点 (100,0,0) 中点 = (52.5, 0, 0)
    assert any(abs(i.anchor[0] - 52.5) < 0.01 for i in topo201)


def test_topo_202_isolated_channel_reported():
    # 单条孤立通道,两端点都无邻居 → TOPO-202(孤立通道)
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    issues = run_topology_rules([a])
    assert any(i.code == "TOPO-202" and i.severity == Severity.BLOCKING for i in issues)


def test_topo_202_connected_channel_no_issue():
    a = _channel("c1", [[0, 0, 0], [5, 0, 0]])
    b = _channel("c2", [[5, 0, 0], [10, 0, 0]])  # 端点重合
    assert not any(i.code == "TOPO-202" for i in run_topology_rules([a, b]))


def test_topo_203_waypoint_near_channel_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    wp = _waypoint("w1", [5, 1, 0])  # 距通道 1m < 3m
    assert not any(i.code == "TOPO-203" for i in run_topology_rules([ch, wp]))


def test_topo_203_waypoint_far_from_channel_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    wp = _waypoint("w1", [5, 10, 0])  # 距通道 10m > 3m
    issues = run_topology_rules([ch, wp])
    topo203 = [i for i in issues if i.code == "TOPO-203"]
    assert len(topo203) == 1
    assert topo203[0].feature_id == "w1"
    assert topo203[0].anchor == (5, 10, 0)  # 锚点=任务点坐标


def test_topo_203_waypoint_no_channels_reported():
    wp = _waypoint("w1", [5, 5, 0])
    issues = run_topology_rules([wp])
    assert any(i.code == "TOPO-203" for i in issues)


def test_topo_204_dock_near_channel_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    dock = _dock("d1", [5, 2, 0])  # 距通道 2m < 3m
    assert not any(i.code == "TOPO-204" for i in run_topology_rules([ch, dock]))


def test_topo_204_dock_far_from_channel_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]])
    dock = _dock("d1", [50, 50, 0])  # 距通道很远
    issues = run_topology_rules([ch, dock])
    assert any(i.code == "TOPO-204" and i.feature_id == "d1" for i in issues)
```

Run: `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/test_rules_topology.py -v`
Expected: FAIL(模块不存在)

- [ ] **Step 2: 实现 rules_topology.py(GREEN)**

创建 `services/map-worker/app/validation/rules_topology.py`:

```python
"""TOPO-2xx 拓扑规则(规格第 164-173 行,全部 BLOCKING)。

TOPO-201:通道端点连通性(端点在容差内应相连,孤立端点报问题)
TOPO-202:孤立通道(不与任何其他通道相连)
TOPO-203:WAYPOINT 到最近通道距离 ≤ 阈值
TOPO-204:DOCK 到最近通道距离 ≤ 阈值

设计:只看 features 几何,不消费 relations(见计划 Task 4 设计说明)。
约束 2:TOPO-201 容差与 M2-5 stitching.py 共用 ENDPOINT_TOLERANCE_M。
"""
from app.config import (
    ENDPOINT_TOLERANCE_M, WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M,
    DOCK_TO_CHANNEL_MAX_DISTANCE_M,
)
from app.features import ParsedFeature
from app.geometry import (
    channel_endpoints, endpoint_distance, nearest_channel_distance,
    feature_centroid, segment_midpoint,
)
from app.validation.result import Issue, Severity


def run_topology_rules(features: list[ParsedFeature]) -> list[Issue]:
    channels = [f for f in features if f.feature_type == "CHANNEL"]
    issues: list[Issue] = []

    issues += _topo_201_endpoint_connectivity(channels)
    issues += _topo_202_isolated_channels(channels)
    issues += _topo_203_waypoints_to_channels(features, channels)
    issues += _topo_204_docks_to_channels(features, channels)
    return issues


def _topo_201_endpoint_connectivity(channels: list[ParsedFeature]) -> list[Issue]:
    """每个端点检查容差内是否有其他通道的端点配对,孤立端点报 TOPO-201。"""
    # 收集所有端点:(feature_id, which_end, coords)
    endpoints = []
    for ch in channels:
        if len(ch.coordinates) < 2:
            continue  # 顶点不足 GEO-101 已覆盖
        first, last = channel_endpoints(ch)
        endpoints.append((ch.id, "first", first))
        endpoints.append((ch.id, "last", last))

    issues = []
    for i, (fid, which, ep) in enumerate(endpoints):
        # 找最近的来自其他通道的端点
        nearest = None
        nearest_d = float("inf")
        for j, (ofid, _, oep) in enumerate(endpoints):
            if i == j or fid == ofid:
                continue
            d = endpoint_distance(ep, oep)
            if d < nearest_d:
                nearest_d = d
                nearest = oep
        if nearest_d > ENDPOINT_TOLERANCE_M:
            # 孤立端点;锚点取该端点与最近其他端点的中点(若存在),否则取自身
            anchor = segment_midpoint(ep, nearest) if nearest is not None else ep
            issues.append(Issue(
                code="TOPO-201", severity=Severity.BLOCKING,
                message=f"通道 {fid} 端点孤立(最近端点距离 {nearest_d:.2f}m > 容差 {ENDPOINT_TOLERANCE_M}m)",
                anchor=anchor, feature_id=fid))
    return issues


def _topo_202_isolated_channels(channels: list[ParsedFeature]) -> list[Issue]:
    """不与任何其他通道端点相连的通道报 TOPO-202。"""
    issues = []
    for ch in channels:
        if len(ch.coordinates) < 2:
            continue
        first, last = channel_endpoints(ch)
        connected = False
        for other in channels:
            if other.id == ch.id:
                continue
            if len(other.coordinates) < 2:
                continue
            ofirst, olast = channel_endpoints(other)
            for ep in (first, last):
                for oep in (ofirst, olast):
                    if endpoint_distance(ep, oep) <= ENDPOINT_TOLERANCE_M:
                        connected = True
                        break
                if connected:
                    break
            if connected:
                break
        if not connected:
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="TOPO-202", severity=Severity.BLOCKING,
                message=f"孤立通道 {ch.id}(不与任何其他通道相连)",
                anchor=(cx, cy, cz), feature_id=ch.id))
    return issues


def _topo_203_waypoints_to_channels(features: list, channels: list) -> list[Issue]:
    issues = []
    for f in features:
        if f.feature_type != "WAYPOINT":
            continue
        coord = f.coordinates[0] if f.coordinates else (0, 0, 0)
        d = nearest_channel_distance(coord, channels)
        if d > WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M:
            issues.append(Issue(
                code="TOPO-203", severity=Severity.BLOCKING,
                message=f"任务点 {f.id} 距最近通道 {d:.2f}m > {WAYPOINT_TO_CHANNEL_MAX_DISTANCE_M}m",
                anchor=tuple(coord), feature_id=f.id))
    return issues


def _topo_204_docks_to_channels(features: list, channels: list) -> list[Issue]:
    issues = []
    for f in features:
        if f.feature_type != "DOCK":
            continue
        coord = f.coordinates[0] if f.coordinates else (0, 0, 0)
        d = nearest_channel_distance(coord, channels)
        if d > DOCK_TO_CHANNEL_MAX_DISTANCE_M:
            issues.append(Issue(
                code="TOPO-204", severity=Severity.BLOCKING,
                message=f"停靠点 {f.id} 距最近通道 {d:.2f}m > {DOCK_TO_CHANNEL_MAX_DISTANCE_M}m",
                anchor=tuple(coord), feature_id=f.id))
    return issues
```

Run: 同 Step 1
Expected: PASS(11 用例)

- [ ] **Step 3: Commit**

```bash
git add services/map-worker/app/validation/rules_topology.py services/map-worker/tests/test_rules_topology.py
git commit -m "feat(map-worker): TOPO-2xx 拓扑规则(端点连通/孤立通道/任务点停靠点到通道距离)"
```

---

### Task 5: rules_business.py BIZ-3xx

**Files:**
- Create: `services/map-worker/app/validation/rules_business.py`
- Test: `services/map-worker/tests/test_rules_business.py`

**Interfaces:**
- Consumes: `ParsedFeature`、`points_of`、`segment_intersects_zone`、`feature_centroid`、`segment_midpoint`(Task 2/M2-2)、`config.CHANNEL_SPEED_LIMIT_MAX_KPH`/`CHANNEL_SPEED_LIMIT_MIN_KPH`、`_bbox_center` 逻辑(从 runner 取包围盒中心,BIZ-301 锚点)。
- Produces: `run_business_rules(features, bbox_center) -> list[Issue]`。

**规则定义(规格第 176-188 行,全部 BLOCKING):**

| Code | 规则 | 锚点 |
|---|---|---|
| BIZ-301 | 至少一个 DOCK 标记 `isLocalizationAnchor` | 点云包围盒中心 |
| BIZ-302 | 定位锚点唯一(多个报问题) | 各锚点坐标 |
| BIZ-303 | CHANNEL 限速 `0 < v ≤ 18 km/h` | 通道几何中心 |
| BIZ-304 | CHANNEL 不穿过 `NO_GO_ZONE`(几何相交) | 相交段中点 |

**BIZ-303 决策:** 规格第 186 行要求"实现前从用户确认限速上限"。用户已确认机器人最高 5 m/s = 18 km/h,故上限取 18.0(Task 3 config)。`speedLimitKph` 缺失/非数值/≤0/ > 18 均报 BIZ-303。

**BIZ-304 决策:** 只检查 `zoneType == "NO_GO_ZONE"` 的 ZONE(禁行区)。其余 ZONE 类型(SPEED_ZONE 等)不参与通道相交判定(规格第 188 行"禁行区"特指 NO_GO_ZONE)。锚点取相交段中点——shapely `intersection` 返回相交几何,取其质心近似。

- [ ] **Step 1: 写失败测试(RED)**

创建 `services/map-worker/tests/test_rules_business.py`:

```python
"""BIZ-3xx 业务安全规则测试(规格第 176-188 行)。"""
from app.features import ParsedFeature
from app.validation.rules_business import run_business_rules
from app.validation.result import Severity

BBOX_CENTER = (0.0, 0.0, 0.0)


def _channel(fid, coords, speed=10.0, **props):
    p = {"direction": "FORWARD", "widthMeters": 1.0, "speedLimitKph": speed, "enabled": True}
    p.update(props)
    return ParsedFeature(fid, "CHANNEL", "LineString", coords, p)


def _dock(fid, coord, anchor=False):
    return ParsedFeature(fid, "DOCK", "Point", [coord],
                         {"dockType": "PARKING", "headingDeg": 0, "clearanceMeters": 1.0,
                          "isLocalizationAnchor": anchor})


def _zone(fid, ring, zone_type="NO_GO_ZONE"):
    return ParsedFeature(fid, "ZONE", "Polygon", [ring],
                         {"zoneType": zone_type, "enabled": True, "speedLimitKph": None})


def test_biz_301_no_anchor_reported():
    docks = [_dock("d1", [0, 0, 0], anchor=False)]
    issues = run_business_rules(docks, BBOX_CENTER)
    biz301 = [i for i in issues if i.code == "BIZ-301"]
    assert len(biz301) == 1
    assert biz301[0].anchor == BBOX_CENTER  # 跨对象,锚点=包围盒中心
    assert biz301[0].feature_id is None


def test_biz_301_has_anchor_no_issue():
    docks = [_dock("d1", [0, 0, 0], anchor=True)]
    assert not any(i.code == "BIZ-301" for i in run_business_rules(docks, BBOX_CENTER))


def test_biz_302_multiple_anchors_reported():
    docks = [_dock("d1", [0, 0, 0], anchor=True), _dock("d2", [10, 10, 0], anchor=True)]
    issues = run_business_rules(docks, BBOX_CENTER)
    biz302 = [i for i in issues if i.code == "BIZ-302"]
    assert len(biz302) >= 1
    assert all(i.severity == Severity.BLOCKING for i in biz302)


def test_biz_302_single_anchor_no_issue():
    docks = [_dock("d1", [0, 0, 0], anchor=True)]
    assert not any(i.code == "BIZ-302" for i in run_business_rules(docks, BBOX_CENTER))


def test_biz_303_valid_speed_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=10.0)
    assert not any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_303_speed_over_limit_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=25.0)  # > 18
    issues = run_business_rules([ch], BBOX_CENTER)
    biz303 = [i for i in issues if i.code == "BIZ-303"]
    assert len(biz303) == 1
    assert biz303[0].feature_id == "c1"


def test_biz_303_speed_zero_or_negative_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=0.0)  # 0 < v 不满足
    assert any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_303_speed_missing_reported():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]],
                       {"direction": "FORWARD", "widthMeters": 1.0, "enabled": True})  # 无 speedLimitKph
    assert any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_304_channel_crosses_no_go_zone_reported():
    ch = _channel("c1", [[0, -5, 0], [0, 5, 0]])  # 穿过禁行区
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]])
    issues = run_business_rules([ch, zone], BBOX_CENTER)
    biz304 = [i for i in issues if i.code == "BIZ-304"]
    assert len(biz304) == 1
    assert biz304[0].feature_id == "c1"


def test_biz_304_channel_outside_no_go_zone_no_issue():
    ch = _channel("c1", [[10, 10, 0], [20, 10, 0]])  # 在禁行区外
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]])
    assert not any(i.code == "BIZ-304" for i in run_business_rules([ch, zone], BBOX_CENTER))


def test_biz_304_non_no_go_zone_not_checked():
    # SPEED_ZONE 不参与通道相交判定
    ch = _channel("c1", [[0, -5, 0], [0, 5, 0]])
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]],
                 zone_type="SPEED_ZONE")
    assert not any(i.code == "BIZ-304" for i in run_business_rules([ch, zone], BBOX_CENTER))
```

Run: `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/test_rules_business.py -v`
Expected: FAIL(模块不存在)

- [ ] **Step 2: 实现 rules_business.py(GREEN)**

创建 `services/map-worker/app/validation/rules_business.py`:

```python
"""BIZ-3xx 业务安全规则(规格第 176-188 行,全部 BLOCKING)。

BIZ-301:至少一个 DOCK 标记 isLocalizationAnchor(ADR-0001 第 4 节:定位链路起点)
BIZ-302:定位锚点唯一(多个报问题)
BIZ-303:CHANNEL 限速 0 < v ≤ 上限(上限 18km/h,基于机器人最高 5m/s)
BIZ-304:CHANNEL 不穿过 NO_GO_ZONE(几何相交判定;其余 ZONE 类型不参与)
"""
from app.config import CHANNEL_SPEED_LIMIT_MAX_KPH, CHANNEL_SPEED_LIMIT_MIN_KPH
from app.features import ParsedFeature
from app.geometry import points_of, segment_intersects_zone, feature_centroid, segment_midpoint
from app.validation.result import Issue, Severity
from shapely.geometry import LineString, Polygon


def run_business_rules(features: list[ParsedFeature],
                       bbox_center: tuple[float, float, float]) -> list[Issue]:
    docks = [f for f in features if f.feature_type == "DOCK"]
    channels = [f for f in features if f.feature_type == "CHANNEL"]
    no_go_zones = [f for f in features
                   if f.feature_type == "ZONE"
                   and f.properties.get("zoneType") == "NO_GO_ZONE"]

    issues: list[Issue] = []
    issues += _biz_301_anchor_exists(docks, bbox_center)
    issues += _biz_302_anchor_unique(docks)
    issues += _biz_303_channel_speed(channels)
    issues += _biz_304_channels_cross_no_go(channels, no_go_zones)
    return issues


def _biz_301_anchor_exists(docks, bbox_center):
    """至少一个 DOCK 的 isLocalizationAnchor=true,否则报 BIZ-301(跨对象,无 featureId)。"""
    has_anchor = any(d.properties.get("isLocalizationAnchor") is True for d in docks)
    if not has_anchor:
        return [Issue(
            code="BIZ-301", severity=Severity.BLOCKING,
            message="缺少定位锚点(至少一个 DOCK 需标记 isLocalizationAnchor)",
            anchor=bbox_center)]
    return []


def _biz_302_anchor_unique(docks):
    """定位锚点唯一,多个报 BIZ-302(每个锚点各报一问题)。"""
    anchors = [d for d in docks if d.properties.get("isLocalizationAnchor") is True]
    if len(anchors) <= 1:
        return []
    issues = []
    for d in anchors:
        coord = d.coordinates[0] if d.coordinates else (0, 0, 0)
        issues.append(Issue(
            code="BIZ-302", severity=Severity.BLOCKING,
            message=f"定位锚点不唯一(检测到 {len(anchors)} 个)",
            anchor=tuple(coord), feature_id=d.id))
    return issues


def _biz_303_channel_speed(channels):
    """CHANNEL 限速 0 < v ≤ 上限,缺失/非数值/越界报 BIZ-303。"""
    issues = []
    for ch in channels:
        v = ch.properties.get("speedLimitKph")
        if v is None or not isinstance(v, (int, float)):
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="BIZ-303", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 限速缺失或非数值",
                anchor=(cx, cy, cz), feature_id=ch.id))
            continue
        if not (CHANNEL_SPEED_LIMIT_MIN_KPH < v <= CHANNEL_SPEED_LIMIT_MAX_KPH):
            cx, cy, cz = feature_centroid(ch)
            issues.append(Issue(
                code="BIZ-303", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 限速 {v} 超出合法范围 (0, {CHANNEL_SPEED_LIMIT_MAX_KPH}]",
                anchor=(cx, cy, cz), feature_id=ch.id))
    return issues


def _biz_304_channels_cross_no_go(channels, no_go_zones):
    """CHANNEL 折线不得穿过 NO_GO_ZONE,相交报 BIZ-304(锚点=相交段中点)。"""
    if not no_go_zones:
        return []
    issues = []
    for ch in channels:
        ch_coords = points_of(ch)
        if len(ch_coords) < 2:
            continue
        for zone in no_go_zones:
            ring = points_of(zone)
            if not segment_intersects_zone(ch_coords, ring):
                continue
            # 相交段中点:取 shapely intersection 质心近似
            anchor = _intersection_centroid(ch_coords, ring)
            issues.append(Issue(
                code="BIZ-304", severity=Severity.BLOCKING,
                message=f"CHANNEL {ch.id} 穿过禁行区 {zone.id}",
                anchor=anchor, feature_id=ch.id))
    return issues


def _intersection_centroid(ch_coords, zone_ring):
    """取相交几何质心作为锚点(规格:相交段中点)。"""
    ring = zone_ring[:-1] if zone_ring[0] == zone_ring[-1] else zone_ring
    line = LineString([(c[0], c[1]) for c in ch_coords])
    poly = Polygon([(c[0], c[1]) for c in ring])
    inter = line.intersection(poly)
    if inter.is_empty:
        # 不应发生(segment_intersects_zone 已判 True),兜底取通道质心
        cx = sum(c[0] for c in ch_coords) / len(ch_coords)
        cy = sum(c[1] for c in ch_coords) / len(ch_coords)
        cz = sum(c[2] if len(c) > 2 else 0.0 for c in ch_coords) / len(ch_coords)
        return (cx, cy, cz)
    c = inter.centroid
    cz = sum(c2[2] if len(c2) > 2 else 0.0 for c2 in ch_coords) / len(ch_coords)
    return (c.x, c.y, cz)
```

Run: 同 Step 1
Expected: PASS(11 用例)

- [ ] **Step 3: Commit**

```bash
git add services/map-worker/app/validation/rules_business.py services/map-worker/tests/test_rules_business.py
git commit -m "feat(map-worker): BIZ-3xx 业务规则(定位锚点/锚点唯一/限速/通道穿禁行区)"
```

---

### Task 6: runner.py 接入 TOPO/BIZ + 端到端测试

**Files:**
- Modify: `services/map-worker/app/validation/runner.py`
- Test: `services/map-worker/tests/test_runner.py`

**Interfaces:**
- Consumes: `run_topology_rules(features)`(Task 4)、`run_business_rules(features, bbox_center)`(Task 5)、`_bbox_center`(runner 已有)。
- Produces: `run_validation` 返回的 `ValidateResponse` 含 INPUT/GEO/TOPO/BIZ 四层 issues,`by_layer` 正确累加 TOPO/BIZ。

- [ ] **Step 1: 写失败测试(RED)**

在 `services/map-worker/tests/test_runner.py` 追加:

```python
def test_topo_201_propagates_to_response():
    """两条断开通道 → TOPO-201 进入响应,by_layer["TOPO"] 累加。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [5, 0, 0]]}, "properties": {"speedLimitKph": 10}},
        {"id": "c2", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[100, 0, 0], [110, 0, 0]]}, "properties": {"speedLimitKph": 10}},
    ])
    resp = run_validation(snap, META)
    assert any(i.code == "TOPO-201" for i in resp.issues)
    assert resp.summary.by_layer["TOPO"] >= 1


def test_biz_304_propagates_with_summary():
    """通道穿过禁行区 → BIZ-304 阻断,blocking_count 累加,by_layer["BIZ"] >= 1。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, -5, 0], [0, 5, 0]]}, "properties": {"speedLimitKph": 10}},
        {"id": "z1", "featureType": "ZONE",
         "geometry": {"type": "Polygon", "coordinates": [[[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]]]},
         "properties": {"zoneType": "NO_GO_ZONE", "enabled": True, "speedLimitKph": None}},
    ])
    resp = run_validation(snap, META)
    assert any(i.code == "BIZ-304" for i in resp.issues)
    assert resp.summary.blocking_count >= 1
    assert resp.summary.by_layer["BIZ"] >= 1


def test_full_clean_map_no_issues():
    """干净地图:单通道+单锚点 DOCK+近通道 WAYPOINT,所有规则通过。"""
    snap = _snap(features=[
        {"id": "c1", "featureType": "CHANNEL",
         "geometry": {"type": "LineString", "coordinates": [[0, 0, 0], [10, 0, 0]]},
         "properties": {"direction": "FORWARD", "widthMeters": 1.0, "speedLimitKph": 10, "enabled": True}},
        {"id": "d1", "featureType": "DOCK",
         "geometry": {"type": "Point", "coordinates": [5, 1, 0]},
         "properties": {"dockType": "CHARGING", "headingDeg": 0, "clearanceMeters": 1.0, "isLocalizationAnchor": True}},
        {"id": "w1", "featureType": "WAYPOINT",
         "geometry": {"type": "Point", "coordinates": [5, 0.5, 0]},
         "properties": {"taskType": "PATROL_POINT", "label": "p1", "headingDeg": 0}},
    ])
    resp = run_validation(snap, META)
    assert resp.issues == []
    assert resp.summary.blocking_count == 0
```

Run: `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/test_runner.py -v`
Expected: FAIL(TOPO/BIZ 规则未接入 runner)

- [ ] **Step 2: 接入 runner(GREEN)**

修改 `services/map-worker/app/validation/runner.py`,在 `run_geometry_rules` 调用后追加:

```python
from app.validation.rules_topology import run_topology_rules
from app.validation.rules_business import run_business_rules

# ... 在 run_validation 内 ...
    issues += run_geometry_rules(features, bbox)
    issues += run_topology_rules(features)            # M2-3 新增
    issues += run_business_rules(features, _bbox_center(point_cloud_meta))  # M2-3 新增
```

Run: 同 Step 1 + 全量 `services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/ -v`
Expected: PASS(48 + 新增,无回归)

- [ ] **Step 3: Commit**

```bash
git add services/map-worker/app/validation/runner.py services/map-worker/tests/test_runner.py
git commit -m "feat(map-worker): runner 接入 TOPO/BIZ 规则(四层校验编排)"
```

---

### Task 7: studio-api 集成测试(退出条件三类问题)

**Files:**
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java`

**Interfaces:**
- Consumes: `@MockBean MapWorkerClient`(M2-2 已建立)+ `prepareManifestUri` helper + `startValidationRaw` helper。
- Produces: 三个用例,直接对应 M2 退出条件——通道断连(TOPO-201)、禁行冲突(BIZ-304)、坐标错误(INPUT-001,已有用例)被阻断并精确定位(锚点落库)。

**说明:** studio-api 侧不实现规则逻辑(规则全在 map-worker),集成测试通过 mock `MapWorkerClient` 返回代表性 issues,验证终态 BLOCKED + issues 落库 + 锚点三维坐标正确。这是退出条件在 studio-api 边界的验证;规则本身的正确性在 map-worker pytest(Task 4/5/6)覆盖。真实全栈 e2e(端到端跑通校验→定位)是 M2-4 前端 validation-panel 的任务。

- [ ] **Step 1: 加退出条件用例**

在 `ValidationApiIntegrationTest` 追加(mock worker 返回代表性 issues):

```java
@Test
void channelDisconnectionBlockedAndAnchored() throws Exception {
    // 退出条件:通道断连(TOPO-201)被阻断并精确定位
    when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
        List.of(new MapWorkerResponse.Issue("TOPO-201", "BLOCKING",
            "通道 c1 端点孤立", "11111111-1111-1111-1111-111111111111",
            new MapWorkerResponse.Anchor(52.5, 0.0, 0.0))),  // 锚点=断开处中点
        new MapWorkerResponse.Summary(1, 0, Map.of("TOPO", 1))));
    // ... prepareManifestUri + lock + POST /validate
    // 断言:终态 BLOCKED,issues 落库 1 条 TOPO-201,anchor (52.5,0,0) 精确
}

@Test
void noGoZoneConflictBlockedAndAnchored() throws Exception {
    // 退出条件:禁行冲突(BIZ-304)被阻断并精确定位
    when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
        List.of(new MapWorkerResponse.Issue("BIZ-304", "BLOCKING",
            "通道穿过禁行区", "22222222-2222-2222-2222-222222222222",
            new MapWorkerResponse.Anchor(0.0, 0.0, 0.0))),  // 锚点=相交段中点
        new MapWorkerResponse.Summary(1, 0, Map.of("BIZ", 1))));
    // ... 断言:终态 BLOCKED,BIZ-304 落库,anchor 精确
}
```

(坐标错误 INPUT-001 已有 `validationBlocksWhenWorkerReturnsBlockingIssue` 或类似覆盖,确认若已有则不重复。)

- [ ] **Step 2: 运行测试**

Run: `mvn -f services/studio-api/pom.xml test -Dtest=ValidationApiIntegrationTest`
Expected: PASS(9 + 新增,无回归)

Run: 全量 `mvn -f services/studio-api/pom.xml test`
Expected: PASS,无回归

- [ ] **Step 3: Commit**

```bash
git add services/studio-api/src/test/java/com/hdmapstudio/studioapi/validation/ValidationApiIntegrationTest.java
git commit -m "test(studio-api): 退出条件三类问题集成测试(通道断连/禁行冲突/坐标错误阻断+锚点定位)"
```

---

### Task 8: 文档收尾

**Files:**
- Modify: `docs/implementation-status.md`

**说明:** 按 CLAUDE.md"完成任务后"要求,每个里程碑完成后更新 implementation-status.md。这是 CHANNEL/DOCK 切片整分支评审两次点出的缺口,M2-2 已固化为显式任务。

- [ ] **Step 1: 更新 implementation-status.md**

在总览表 M2-2 行后加 M2-3 行;在 M2-2 章节后加 M2-3 完整章节(产出物、测试结果、3 MEDIUM 清理完成、核心不变量、Deferred、交接契约)。

- [ ] **Step 2: Commit**

```bash
git add docs/implementation-status.md
git commit -m "docs: M2-3 完成记录(TOPO/BIZ 规则 + M2-2 遗留清理)"
```

---

## 验证(Verification)

### map-worker(Python)

```bash
# 全量单元测试(M2-2 的 48 + M2-3 新增)
services/map-worker/.venv/Scripts/python -m pytest services/map-worker/tests/ -v
# 期望: 全部通过,含 TOPO-2xx(11) + BIZ-3xx(11) + geometry 扩展 + runner 端到端
```

### studio-api(Java)

```bash
mvn -f services/studio-api/pom.xml test
# 期望: 全量通过(128 + Task 1/Task 7 新增),无回归
```

### compose 集成冒烟

```bash
docker compose -f infra/compose/docker-compose.yml build map-worker
# 期望: 镜像构建成功

# 启动整栈后冒烟:POST /internal/validate 带含断连通道的快照 → 200 + issues 含 TOPO-201
# (可选,真实全栈端到端验证留 M2-4 前端 validation-panel 时一并做)
```

### 退出条件核对(蓝图第 10 节 M2)

| 退出条件要求 | 覆盖规则 | 验证方式 |
|---|---|---|
| 通道断连能被阻断并精确定位 | TOPO-201(锚点=断开处中点) | map-worker pytest(Task 4)+ studio-api 集成测试(Task 7) |
| 禁行冲突能被阻断并精确定位 | BIZ-304(锚点=相交段中点) | map-worker pytest(Task 5)+ studio-api 集成测试(Task 7) |
| 坐标错误能被阻断并精确定位 | INPUT-001/002(M2-2 已实现) | M2-2 已覆盖 |

**M2-3 完成时退出条件的规则层 + studio-api 边界验证齐备;真实浏览器"注入问题→校验→定位→修复→复检"端到端是 M2-4 validation-panel 的任务。**

### M2-2 遗留清理核对

| MEDIUM | 修复 | 验证 |
|---|---|---|
| M1 traceId 透传 worker 端不读 | Task 1 Step 1-2 | `test_validate_endpoint_logs_trace_id` |
| M2 featureId UUID vs str 不对称 | Task 1 Step 3-4 | `validate_mapsMalformedBodyToCallException`(补反序列化异常转译,保持 UUID 类型) |
| M3 TX2 自身失败致卡 RUNNING | Task 1 Step 5-6 | TX2 兜底 try/catch + TODO(不引入后台扫描) |

---

## 交接契约(M2-4/M2-5 固定接口)

- `run_validation(snapshot_content, point_cloud_meta) -> ValidateResponse` 现在跑 INPUT/GEO/TOPO/BIZ 四层规则;M2-4 前端 validation-panel 直接消费 `ValidateResponse.issues`(含 TOPO/BIZ code)与 `summary.by_layer`,不改规则逻辑。
- `ValidationIssue.code` 的 `TOPO-2xx`/`BIZ-3xx` 前缀是 M2-4 前端按层分组展示的稳定契约;`feature_id` 可空(跨对象问题 TOPO-201 多端点/BIZ-301 无 featureId)。
- `MapWorkerResponse.Issue.featureId` 保持 `UUID`(Task 1 裁决:不动 V4 列类型);`MapWorkerClient` 已补反序列化异常 catch,worker 返回非 UUID featureId 会显式转 `MapWorkerCallException`→FAILED,M2-5 stitching.py 若产出非 UUID 标识会走同条 FAILED 兜底而非静默逃逸。
- `ENDPOINT_TOLERANCE_M`(0.5m)是 TOPO-201 与 M2-5 `stitching.py` 的共用容差(约束 2);M2-5 必须复用 `config.py` 此常量,不得另写。
- `segment_intersects_zone`/`nearest_channel_distance`/`channel_endpoints`(geometry.py,Task 2)是 M2-5 缝合与回读验证可复用的几何工具,不要重新实现。
- BIZ-303 限速上限 `CHANNEL_SPEED_LIMIT_MAX_KPH`(18.0)基于机器人最高 5 m/s,产品确认后改 `config.py` 即可,规则逻辑不变。
- BIZ-304 只检查 `zoneType == "NO_GO_ZONE"`;M2-5 若把其他 ZONE 类型编入包,需重新评估相交判定范围。
