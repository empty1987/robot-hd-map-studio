package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerCallException;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import java.math.BigDecimal;
import java.util.List;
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
 * PackageModule 端到端集成测试(M2-6 Task 5)。
 *
 * <p>覆盖构建三态:READY(worker 返回空 issues)/ FAILED(LL2-4xx 业务失败)/
 * 系统故障(map-worker 不可达,不落库,允许重试)。MapWorkerClient 与 ManifestService
 * 以 @MockBean 替换,避免依赖真实 map-worker 容器与 MinIO。测试结构与
 * {@link com.hdmapstudio.studioapi.validation.ValidationApiIntegrationTest} 一致。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class PackageApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /**
     * 默认(绿)桩:manifest 带合法 bbox;worker validate 返回空 issues → PASSED;
     * worker build 返回空 issues → 终态 READY。passedValidationRunId 依赖 validate 绿桩。
     */
    @BeforeEach
    void stubDefaults() {
        lenient().when(manifestService.readManifest(any())).thenReturn(fixtureManifest());
        lenient().when(mapWorkerClient.validate(any())).thenReturn(
                new com.hdmapstudio.studioapi.validation.MapWorkerResponse(List.of(),
                        new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Summary(
                                0, 0, java.util.Map.of())));
        lenient().when(mapWorkerClient.build(any())).thenReturn(new BuildResponse(
                "s3://lanelet2/run/snap.osm", "a".repeat(64), List.of()));
    }

    private PointCloudManifest fixtureManifest() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0)));
        return m;
    }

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

    /** 走完整链路拿到一个 status=PASSED 的 validationRunId。 */
    private String passedValidationRunId(String sessionId, String editorToken) throws Exception {
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        String body = mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asText();
    }

    @Test
    void buildReturnsReadyPackageWithHashChainFields() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.osmObjectKey").value("s3://lanelet2/run/snap.osm"))
                .andExpect(jsonPath("$.lanelet2Sha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.pointCloudSha256").isNotEmpty())
                .andExpect(jsonPath("$.issues").isArray())
                .andExpect(jsonPath("$.issues.length()").value(0));
    }

    @Test
    void buildIsIdempotent_secondCallDoesNotInvokeWorkerAgain() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        String first = mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode firstJson = objectMapper.readTree(first);
        JsonNode secondJson = objectMapper.readTree(second);
        assertThat(firstJson.get("id").asText()).isEqualTo(secondJson.get("id").asText());
        verify(mapWorkerClient, times(1)).build(any());
    }

    @Test
    void buildReturnsFailedPackageWhenWorkerReportsIssues() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        var issue = new BuildResponse.Issue("LL2-402", "BLOCKING", "路由图断连", null,
                new BuildResponse.Anchor(0, 0, 0));
        when(mapWorkerClient.build(any())).thenReturn(new BuildResponse(null, null, List.of(issue)));

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.osmObjectKey").doesNotExist())
                .andExpect(jsonPath("$.lanelet2Sha256").doesNotExist())
                .andExpect(jsonPath("$.issues.length()").value(1))
                .andExpect(jsonPath("$.issues[0].code").value("LL2-402"));
    }

    @Test
    void buildRejectsWhenValidationRunNotPassed() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        // worker 返回 BLOCKING issue → 校验终态 BLOCKED(非 PASSED)
        var blocking = new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Issue(
                "GEO-101", "BLOCKING", "自交", null,
                new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Anchor(0, 0, 0));
        // stubDefaults() 只桩了 build();此处单独对 validate() 打桩返回 BLOCKING,制造 BLOCKED 终态
        when(mapWorkerClient.validate(any())).thenReturn(
                new com.hdmapstudio.studioapi.validation.MapWorkerResponse(
                        List.of(blocking),
                        new com.hdmapstudio.studioapi.validation.MapWorkerResponse.Summary(1, 0, java.util.Map.of())));
        String body = mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andReturn().getResponse().getContentAsString();
        String runId = objectMapper.readTree(body).get("id").asText();

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_NOT_PASSED"));
    }

    @Test
    void getPackageReturns404WhenNotBuilt() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MAP_PACKAGE_NOT_FOUND"));
    }

    @Test
    void getPackageReturnsBuiltPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));
    }

    @Test
    void reviewerCanReadButCannotBuild() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        String runId = passedValidationRunId(sessionId, editorToken);
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/validation-runs/{id}/package", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void buildPropagates500WhenWorkerUnreachable_noRecordPersisted() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String runId = passedValidationRunId(sessionId, editorToken);
        // 用 doThrow().when() 而非 when().thenThrow():后者会先真实调用 build(any()),
        // 若已有 thenThrow 桩会直接抛异常,导致 stub 设置失败。此处重试换桩同理。
        doThrow(new MapWorkerCallException("map-worker 超时", new RuntimeException()))
                .when(mapWorkerClient).build(any());

        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().is5xxServerError());

        // 允许重试:换一次成功桩,再次调用应正常产出 READY(证明第一次失败没有落任何脏记录)
        doReturn(new BuildResponse(
                "s3://lanelet2/retry.osm", "c".repeat(64), List.of()))
                .when(mapWorkerClient).build(any());
        mockMvc.perform(post("/api/v1/validation-runs/{id}/build", runId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.osmObjectKey").value("s3://lanelet2/retry.osm"));
    }
}
