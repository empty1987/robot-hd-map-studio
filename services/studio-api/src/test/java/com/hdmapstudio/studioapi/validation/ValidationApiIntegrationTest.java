package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ValidationModule 端到端集成测试(M2-2)。
 *
 * <p>覆盖校验闭环三终态:PASSED(worker 返回空 issues)/ BLOCKED(BLOCKING issue)/
 * FAILED(worker 调用抛异常)。MapWorkerClient 与 ManifestService 以 @MockBean 替换,
 * 避免依赖真实 map-worker 容器与 MinIO;fixture 资产经 PATCH 写入 manifestUri,
 * 使 buildWorkerRequest 能走到被 mock 的 ManifestService。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ValidationApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RevisionSnapshotRepository snapshotRepository;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 默认(绿)桩:manifest 带合法 bbox;worker 返回空 issues → 终态 PASSED。 */
    @BeforeEach
    void stubDefaults() {
        lenient().when(manifestService.readManifest(any()))
                .thenReturn(fixtureManifest());
        lenient().when(mapWorkerClient.validate(any()))
                .thenReturn(new MapWorkerResponse(List.of(),
                        new MapWorkerResponse.Summary(0, 0, Map.of())));
    }

    private PointCloudManifest fixtureManifest() {
        var m = new PointCloudManifest();
        // openapi 生成器将 number[] 映射为 List<BigDecimal>,故用 BigDecimal.valueOf
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0),
                BigDecimal.valueOf(1.0),
                BigDecimal.valueOf(1.0)));
        return m;
    }

    /**
     * fixture 资产默认无 manifestUri(SessionFixtures 只登记资产)。
     * buildWorkerRequest 要求 manifestUri 非空,故取会话 assetId 后用 SYSTEM_WORKER
     * token PATCH 一个 manifestUri(真实读取已被 mock 的 ManifestService 接管)。
     */
    private void prepareManifestUri(String sessionId, String editorToken) throws Exception {
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText();
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://manifest/fixture.json\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void startValidationFreezesSnapshotAndReachesPassedTerminalState() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        long snapshotCountBefore = snapshotRepository.count();

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.ruleSetVersion").value("2026.1"))
                .andExpect(jsonPath("$.snapshotHash").isNotEmpty())
                .andExpect(jsonPath("$.finishedAt").exists())
                .andReturn().getResponse().getContentAsString();

        JsonNode run = objectMapper.readTree(body);
        assertThat(snapshotRepository.count()).isEqualTo(snapshotCountBefore + 1L);
        assertThat(run.get("snapshotHash").asText()).hasSize(64);
    }

    @Test
    void identicalDraftContentProducesIdenticalSnapshotHash() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String first = startValidationAndReadHash(sessionId, editorToken);
        String second = startValidationAndReadHash(sessionId, editorToken);

        // 草稿内容没变,两次冻结必须得到同一个哈希——这是哈希链可信的前提
        assertThat(first).isEqualTo(second);
    }

    @Test
    void getValidationRunReturnsPersistedRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId))
                .andExpect(jsonPath("$.status").value("PASSED"));
    }

    @Test
    void listIssuesReturnsEmptyListForFreshRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void unknownValidationRunReturns404WithValidationRunNotFound() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/validation-runs/{id}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("VALIDATION_RUN_NOT_FOUND"));
    }

    @Test
    void reviewerCanReadButCannotStartValidation() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        String runId = startValidationAndReadId(sessionId, editorToken);

        // 读:允许
        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());

        // 写:拒绝
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void noTokenIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/validation-runs/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void validationBlocksWhenWorkerReturnsBlockingIssue() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // 覆盖默认桩:worker 返回 1 个 BLOCKING issue(几何自交,锚点=几何质心 0.25,0.5,0.0)
        var blocking = new MapWorkerResponse.Issue(
                "GEO-101", "BLOCKING", "线段自交", null,
                new MapWorkerResponse.Anchor(0.25, 0.5, 0.0));
        when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
                List.of(blocking),
                new MapWorkerResponse.Summary(1, 0, Map.of("WAYPOINT", 1))));

        String runId = startValidationAndReadId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.summary.blockingCount").value(1));

        // 阻塞性结论落库且可查(不变量:阻塞项门禁 + 问题定位)
        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("GEO-101"))
                .andExpect(jsonPath("$[0].severity").value("BLOCKING"))
                .andExpect(jsonPath("$[0].featureId").doesNotExist())  // featureId 为 null,JSON 序列化时不出现
                .andExpect(jsonPath("$[0].anchor.x").value(0.25))      // 坐标错误类锚点定位(退出条件三类齐全)
                .andExpect(jsonPath("$[0].anchor.y").value(0.5));
    }

    @Test
    void channelDisconnectionBlockedAndAnchored() throws Exception {
        // 退出条件:通道断连(TOPO-201)被阻断并精确定位(锚点=断开处中点 52.5,0,0)
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // 覆盖默认桩:worker 返回 1 个 BLOCKING issue(通道端点孤立)
        var topoIssue = new MapWorkerResponse.Issue(
                "TOPO-201", "BLOCKING", "通道 c1 端点孤立",
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                new MapWorkerResponse.Anchor(52.5, 0.0, 0.0));
        when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
                List.of(topoIssue),
                new MapWorkerResponse.Summary(1, 0, Map.of("TOPO", 1))));

        String runId = startValidationAndReadId(sessionId, editorToken);

        // 约束 8:BLOCKING issue → 终态 BLOCKED(业务结论,非系统故障)
        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.summary.blockingCount").value(1));

        // issue 落库且锚点三维坐标精确(退出条件:精确定位)
        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("TOPO-201"))
                .andExpect(jsonPath("$[0].severity").value("BLOCKING"))
                .andExpect(jsonPath("$[0].featureId").value("11111111-1111-1111-1111-111111111111"))
                .andExpect(jsonPath("$[0].anchor.x").value(52.5))
                .andExpect(jsonPath("$[0].anchor.y").value(0.0))
                .andExpect(jsonPath("$[0].anchor.z").value(0.0));
    }

    @Test
    void noGoZoneConflictBlockedAndAnchored() throws Exception {
        // 退出条件:禁行冲突(BIZ-304)被阻断并精确定位(锚点=相交段中点 1.5,2.5,0.0,非零值具判别力)
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // 覆盖默认桩:worker 返回 1 个 BLOCKING issue(通道穿过禁行区)
        var bizIssue = new MapWorkerResponse.Issue(
                "BIZ-304", "BLOCKING", "通道穿过禁行区",
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                new MapWorkerResponse.Anchor(1.5, 2.5, 0.0));
        when(mapWorkerClient.validate(any())).thenReturn(new MapWorkerResponse(
                List.of(bizIssue),
                new MapWorkerResponse.Summary(1, 0, Map.of("BIZ", 1))));

        String runId = startValidationAndReadId(sessionId, editorToken);

        // 约束 8:BLOCKING issue → 终态 BLOCKED
        mockMvc.perform(get("/api/v1/validation-runs/{id}", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.summary.blockingCount").value(1));

        // issue 落库且锚点三维坐标精确(退出条件:精确定位)
        mockMvc.perform(get("/api/v1/validation-runs/{id}/issues", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("BIZ-304"))
                .andExpect(jsonPath("$[0].severity").value("BLOCKING"))
                .andExpect(jsonPath("$[0].featureId").value("22222222-2222-2222-2222-222222222222"))
                .andExpect(jsonPath("$[0].anchor.x").value(1.5))
                .andExpect(jsonPath("$[0].anchor.y").value(2.5))
                .andExpect(jsonPath("$[0].anchor.z").value(0.0));
    }

    @Test
    void validationFailsWhenWorkerCallThrows() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);
        // 前置条件:会话需已有草稿(revision),取锁创建 version=0 草稿
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        // 覆盖默认桩:worker 超时/5xx → MapWorkerCallException → FAILED(约束 6:系统故障)
        when(mapWorkerClient.validate(any()))
                .thenThrow(new MapWorkerCallException("map-worker 超时", new RuntimeException()));

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // 约束 6:FAILED = 系统故障,用户重试;HTTP 200(端点成功执行,终态是 FAILED)
        assertThat(objectMapper.readTree(body).get("status").asText()).isEqualTo("FAILED");
    }

    private String startValidationAndReadHash(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("snapshotHash").asText();
    }

    private String startValidationAndReadId(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("id").asText();
    }

    private String startValidationRaw(String sessionId, String token) throws Exception {
        // 前置条件 1:资产需有 manifestUri(buildWorkerRequest 要求非空)。
        prepareManifestUri(sessionId, token);
        // 前置条件 2:会话必须已存在草稿(revision),取锁创建 version=0 草稿;同 editor 续期无副作用。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        return mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }
}
