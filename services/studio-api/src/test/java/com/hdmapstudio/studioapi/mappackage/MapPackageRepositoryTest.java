package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.MapWorkerResponse;
import java.math.BigDecimal;
import java.time.Instant;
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
 * MapPackageRepository 存取往返集成测试(M2-6 Task 3)。
 *
 * <p>R-SCAN-1 裁决:简报 Step 3 代码块用 {@code UUID.randomUUID()} 填 validationRunId
 * 与 revisionId,但 V5 DDL 中这两列是 NOT NULL 外键(REFERENCES validation_run(id) /
 * map_revision(id)),save 必触发 FK 违约。本测试以 prose 为准,走完整 API 链路
 * (SessionFixtures → prepareManifestUri → lock → validate)拿到真实的
 * validationRunId/revisionId/pointCloudAssetId,废弃代码块里的两个 randomUUID。
 *
 * <p>MapWorkerClient 与 ManifestService 以 @MockBean 替换,使 validate() 返回空 issues
 * → 终态 PASSED,产出真实可引用的 validation_run 行(满足 FK 约束)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class MapPackageRepositoryTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private MapPackageRepository repository;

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
    void saveAndFindByValidationRunId() throws Exception {
        // 走完整 API 链路拿到真实的 validationRunId/revisionId/pointCloudAssetId(R-SCAN-1)
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        prepareManifestUri(sessionId, editorToken);

        // lock 创建 version=0 草稿(map_revision 行),满足 revision_id FK 约束
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        // validate 冻结快照 + 建 validation_run 行(终态 PASSED),满足 validation_run_id FK 约束
        String validateBody = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode run = objectMapper.readTree(validateBody);
        UUID validationRunId = UUID.fromString(run.get("id").asText());
        UUID revisionId = UUID.fromString(run.get("revisionId").asText());

        // pointCloudAssetId 从 GET session 响应取(简报代码块这部分是对的)
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID assetId = UUID.fromString(objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText());

        var entity = new MapPackageEntity();
        entity.setId(UUID.randomUUID());
        entity.setValidationRunId(validationRunId);
        entity.setRevisionId(revisionId);
        entity.setPointCloudAssetId(assetId);
        entity.setStatus("READY");
        entity.setOsmObjectKey("s3://lanelet2/run-1/snap-1.osm");
        entity.setLanelet2Sha256("a".repeat(64));
        entity.setPointCloudSha256("b".repeat(64));
        entity.setRuleSetVersion("2026.1");
        entity.setIssuesJson(null);
        entity.setCreatedAt(Instant.now());
        repository.save(entity);

        var found = repository.findByValidationRunId(entity.getValidationRunId());
        assertThat(found).isPresent();
        assertThat(found.get().getStatus()).isEqualTo("READY");
        assertThat(found.get().getOsmObjectKey()).isEqualTo("s3://lanelet2/run-1/snap-1.osm");
    }

    @Test
    void findByValidationRunId_returnsEmptyWhenNotFound() {
        assertThat(repository.findByValidationRunId(UUID.randomUUID())).isEmpty();
    }
}
