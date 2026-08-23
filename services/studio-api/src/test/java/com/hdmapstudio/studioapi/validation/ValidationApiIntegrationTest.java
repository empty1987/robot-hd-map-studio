package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ValidationModule 端到端集成测试(M2-1)。
 *
 * <p>本片只覆盖骨架:快照冻结、ValidationRun 创建与查询、权限边界。校验规则本身
 * 在 M2-2/M2-3 实现,因此这里创建出来的 run 一律停在 RUNNING。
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

    @Test
    void startValidationFreezesSnapshotAndCreatesRunningRun() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        // 前置条件:createSessionWithAssetFixture 只登记资产、未取锁,此处取锁以创建草稿
        // (version=0),否则 startValidation 会因会话尚无草稿返回 REVISION_NOT_FOUND。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());
        long snapshotCountBefore = snapshotRepository.count();

        String body = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.ruleSetVersion").value("2026.1"))
                .andExpect(jsonPath("$.snapshotHash").isNotEmpty())
                .andExpect(jsonPath("$.finishedAt").doesNotExist())
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode run = objectMapper.readTree(body);
        // 快照实际落库了,不是只算了个哈希:本次调用恰好新增一行(用 delta 而非绝对值,
        // 因为测试共享同一 Testcontainers 实例,其他测试也会插入快照)。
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
                .andExpect(jsonPath("$.status").value("RUNNING"));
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

    private String startValidationAndReadHash(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("snapshotHash").asText();
    }

    private String startValidationAndReadId(String sessionId, String token) throws Exception {
        return objectMapper.readTree(startValidationRaw(sessionId, token)).get("id").asText();
    }

    private String startValidationRaw(String sessionId, String token) throws Exception {
        // 前置条件:会话必须已存在草稿(revision)才能冻结快照。createSessionWithAssetFixture
        // 只登记了资产、未取锁,因此首次调用时先取锁以创建 version=0 的草稿;同一 editor
        // 再次调用是续期,无副作用。这是规格隐含的前置状态,不是放宽任何断言。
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
