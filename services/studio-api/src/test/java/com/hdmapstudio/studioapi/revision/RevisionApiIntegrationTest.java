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

    @Test
    void submittingNewOperationsAppliesAllAndIncrementsVersionOnce() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        String op2 = java.util.UUID.randomUUID().toString();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"NOOP","payload":{"a":1}},
                  {"operationId":"%s","type":"NOOP","payload":{"a":2}}
                ]}
                """.formatted(op1, op2);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(2));
    }

    @Test
    void resubmittingSameBatchIsPureRetryAndDoesNotBumpVersion() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"NOOP","payload":{}}
                ]}
                """.formatted(op1);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 网络抖动导致客户端不确定第一次请求是否送达,原样重放同一批次:
        // expectedVersion 仍传 0(客户端认知里的旧版本),服务端应该识别出这批
        // 操作全部已存在,直接返回当前版本(1),appliedCount=0,不报冲突。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(0));
    }

    @Test
    void mixedNewAndDuplicateOperationsOnlyAppliesNewOnes() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(op1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        String op2 = java.util.UUID.randomUUID().toString();
        // 第二批混合了已应用的 op1 和全新的 op2,还要用最新版本号(1)重新提交
        // ——expectedVersion 已经不是 0 了,前端应该先感知到第一批成功、更新
        // 本地版本号再打包下一批,这正是"整批原子提交、单个 ETag"设计要求
        // 客户端做的事。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}},
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(op1, op2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.appliedCount").value(1));
    }

    @Test
    void duplicateOperationIdWithinSameBatchIsDeduplicated() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        String op1 = java.util.UUID.randomUUID().toString();
        // 同一个 operationId 在同一批里出现两次(客户端 bug 场景):
        // 不应该因为主键冲突而 500,应该只应用一次。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{"first":true}},
                                  {"operationId":"%s","type":"NOOP","payload":{"second":true}}
                                ]}
                                """.formatted(op1, op1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(1));
    }

    @Test
    void submittingWithStaleExpectedVersionReturnsRevisionConflictAndAppliesNothing() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":99,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(java.util.UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));

        // 冲突后版本号必须原封不动(没有任何写入发生)。读取草稿详情的 GET 端点
        // 是 Task 6 的产出,M1-1 尚未实现,这里直接查仓储验证,与
        // differentActorCanAcquireLockAfterItExpires 用例一致的做法。
        MapRevisionEntity entity =
                revisionRepository.findById(java.util.UUID.fromString(lock.revisionId)).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(entity.getVersion()).isZero();
    }

    @Test
    void submittingOperationsWithoutValidLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", java.util.UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(java.util.UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void gettingRevisionReturnsCurrentVersionAndLockState() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(lock.revisionId))
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.lockHolderSubject").value("editor-1"));
    }

    @Test
    void reviewerRoleCanReadRevisionButNotAcquireLock() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk());
    }

    @Test
    void gettingNonExistentRevisionReturns404() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get(
                        "/api/v1/map-revisions/{revisionId}",
                        "11111111-1111-1111-1111-111111111111")
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REVISION_NOT_FOUND"));
    }

    @Test
    void releasedLockHasNullLockFieldsInRevisionRead() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // 释放锁
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken))
                .andExpect(status().isNoContent());

        // 读取草稿,验证 lockHolderSubject 和 lockExpiresAt 都为 null
        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(lock.revisionId))
                .andExpect(jsonPath("$.lockHolderSubject").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.lockExpiresAt").value(org.hamcrest.Matchers.nullValue()));
    }

    /** 测试内部小工具:获取锁并把 revisionId/lockToken 一起返回,减少重复代码。 */
    private record AcquiredLock(String revisionId, String lockToken) {}

    private AcquiredLock acquireLock(String sessionId, String editorToken) throws Exception {
        String response = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andReturn().getResponse().getContentAsString();
        var json = objectMapper.readTree(response);
        return new AcquiredLock(json.get("revisionId").asText(), json.get("lockToken").asText());
    }
}
