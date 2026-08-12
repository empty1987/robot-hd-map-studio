package com.hdmapstudio.studioapi.revision;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * RevisionModule 端到端集成测试(M1-1)。
 *
 * <p>覆盖 CLAUDE.md 要求的三类场景:锁冲突、操作幂等、ETag(版本号)冲突。
 * 本任务先覆盖锁的获取/续期部分。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class RevisionApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private MapRevisionRepository revisionRepository;

    @Test
    void acquiringLockOnFreshSessionCreatesRevisionAndTransitionsToEditing() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.revisionId").isNotEmpty())
                .andExpect(jsonPath("$.lockToken").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());

        // 会话状态应从 ASSET_INGESTED 推进到 EDITING。
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.status").value("EDITING"));
    }

    @Test
    void sameHolderReacquiringLockRenewsWithoutChangingToken() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String firstResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String firstToken = objectMapper.readTree(firstResponse).get("lockToken").asText();

        String secondResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String secondToken = objectMapper.readTree(secondResponse).get("lockToken").asText();

        org.assertj.core.api.Assertions.assertThat(secondToken).isEqualTo(firstToken);
    }

    @Test
    void differentActorAcquiringHeldLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + firstEditorToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void differentActorCanAcquireLockAfterItExpires() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + firstEditorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        // 不真的等 45 秒 TTL:直接通过仓储把 lockExpiresAt 改到过去,
        // 模拟"心跳续期停了、锁已过期"这个状态,而不依赖真实时间流逝。
        MapRevisionEntity entity = revisionRepository.findById(java.util.UUID.fromString(revisionId)).orElseThrow();
        entity.setLockExpiresAt(java.time.Instant.now().minusSeconds(1));
        revisionRepository.save(entity);

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lockToken").isNotEmpty());
    }

    @Test
    void acquiringLockOnNonExistentSessionReturns404() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post(
                        "/api/v1/map-sessions/{sessionId}/revision/lock",
                        "11111111-1111-1111-1111-111111111111")
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void nonEditorRoleCannotAcquireLock() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void releasingHeldLockSucceedsAndAllowsImmediateReacquisitionByOthers() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + firstEditorToken))
                .andReturn().getResponse().getContentAsString();
        var lockJson = objectMapper.readTree(lockResponse);
        String revisionId = lockJson.get("revisionId").asText();
        String lockToken = lockJson.get("lockToken").asText();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + firstEditorToken)
                        .header("X-Lock-Token", lockToken))
                .andExpect(status().isNoContent());

        // 释放后,另一个用户应该能立即获取到锁(不受之前持有者影响)。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + secondEditorToken))
                .andExpect(status().isOk());
    }

    @Test
    void releasingWithMismatchedLockTokenReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", "99999999-9999-9999-9999-999999999999"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void releasingWithoutLockTokenHeaderReturns400WithApiErrorBody() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String lockResponse = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        String revisionId = objectMapper.readTree(lockResponse).get("revisionId").asText();

        // 缺失必填的 X-Lock-Token 头:必须落到 GlobalExceptionHandler,
        // 返回契约里的 ApiError JSON,而不是 Spring 默认的空/HTML 400 页面。
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }
}
