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
 * <p>覆盖 CLAUDE.md 要求的三类场景:锁冲突、操作幂等、ETag(版本号)冲突,
 * 外加角色权限边界、请求体校验兜底与一条贯通全生命周期的剧本
 * (取锁 → 提交 → 读取 → 释放)。
 *
 * <p>夹具用 {@code createSessionWithAssetFixture}:RevisionModule 拒绝为尚未绑定
 * 点云资产的会话开草稿,所以前置状态必须包含一份已登记的资产。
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
    @Autowired private EditOperationRepository operationRepository;

    @Test
    void acquiringLockOnFreshSessionCreatesRevisionAndTransitionsToEditing() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void releasingHeldLockSucceedsAndAllowsImmediateReacquisitionByOthers() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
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

    @Test
    void acquiringLockOnSessionWithoutBoundAssetIsRejected() throws Exception {
        // 没有登记点云资产的会话:草稿一旦建起来就永远凑不齐
        // pointCloudAssetId/SHA256/坐标基准 这条哈希链(CLAUDE.md 冻结不变量),
        // 必须在取锁这一步就挡住,而不是等到 M2 校验阶段才发现。
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSET_INCOMPLETE"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void staleExpectedVersionConflictCarriesCurrentVersionInDetails() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // 先推进到 version=1
        submitSingleOperation(lock, editorToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isOk());

        // 再用过期的 expectedVersion=0 提交一条全新操作 → 冲突,且必须结构化回传当前版本号,
        // 否则 M1-4 只能去正则匹配中文错误文案才能 rebase。
        submitSingleOperation(lock, editorToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVISION_CONFLICT"))
                .andExpect(jsonPath("$.details.currentVersion").value(1));
    }

    @Test
    void submittingOperationIdOwnedByAnotherRevisionIsRejected() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String sessionA =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String sessionB =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        var lockA = acquireLock(sessionA, editorToken);
        var lockB = acquireLock(sessionB, editorToken);

        String opId = java.util.UUID.randomUUID().toString();
        submitSingleOperation(lockA, editorToken, 0, opId).andExpect(status().isOk());

        // 把已归属草稿 A 的 operationId 重放到草稿 B(M1-4 断网重放队列在草稿切换后
        // 重放,是真实触发路径):不能静默当成"已应用"吞掉,必须显式拒绝。
        submitSingleOperation(lockB, editorToken, 0, opId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.conflictingOperationIds[0]").value(opId));

        // 草稿 B 必须完全没有被推进。
        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lockB.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void submittingWithoutExpectedVersionReturns400WithApiErrorBody() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // expectedVersion 是契约里的必填字段。缺失时必须走 Bean Validation 变成
        // 400 + ApiError,而不是在控制器把 null 拆箱成 long 时 NPE 变 500。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"operations":[
                                  {"operationId":"%s","type":"NOOP","payload":{}}
                                ]}
                                """.formatted(java.util.UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                // 响应体不得回传 MethodArgumentNotValidException#getMessage() 拼出的
                // 完整方法签名(会暴露内部类名/包路径),用是否包含项目包名作为泄露的代理指标。
                .andExpect(
                        jsonPath("$.message")
                                .value(
                                        org.hamcrest.Matchers.not(
                                                org.hamcrest.Matchers.containsString(
                                                        "com.hdmapstudio"))))
                // 但仍要把具体失败字段结构化回传,方便客户端定位。
                .andExpect(jsonPath("$.details.invalidFields[0]").value("expectedVersion"));
    }

    @Test
    void submittingMalformedJsonBodyReturns400WithApiErrorBody() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{ this is not json "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void submittingEmptyOperationsArrayIsAcceptedAsNoOp() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // 空批次契约上合法(前端节流窗口内没有攒到操作):不推进版本、不报错。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.appliedCount").value(0));
    }

    @Test
    void submittingWithExpiredLockReturnsLockConflict() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // 令牌正确但锁已过期(心跳停了)——requireValidLock 的"过期"分支,
        // 与"令牌不匹配"分支是两条不同的拒绝路径,分别覆盖。
        MapRevisionEntity entity =
                revisionRepository.findById(java.util.UUID.fromString(lock.revisionId)).orElseThrow();
        entity.setLockExpiresAt(java.time.Instant.now().minusSeconds(1));
        revisionRepository.save(entity);

        submitSingleOperation(lock, editorToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void submittingAfterLockReleasedReturnsLockConflict() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken))
                .andExpect(status().isNoContent());

        // 释放之后草稿上根本没有锁——requireValidLock 的"未持有"分支。
        submitSingleOperation(lock, editorToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void nonEditorRolesCannotReleaseLockOrSubmitOperations() throws Exception {
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String reviewerToken = JwtTestSupport.tokenFor(jwtService, "reviewer-1", "MAP_REVIEWER");
        var lock = acquireLock(sessionId, editorToken);

        // 写端点对非 MAP_EDITOR 一律 403,即使携带了正确的 lockToken。
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", lock.revisionId)
                        .header("Authorization", "Bearer " + reviewerToken)
                        .header("X-Lock-Token", lock.lockToken))
                .andExpect(status().isForbidden());

        submitSingleOperation(lock, reviewerToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isForbidden());
    }

    @Test
    void fullLifecycleAcquireSubmitReadRelease() throws Exception {
        // 一条贯通的剧本:取锁 → 提交两批 → GET 读到推进后的版本 → 释放 → 他人可再取。
        // 单个任务粒度的用例各自只验证一环,这条负责证明四个端点串起来确实自洽。
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String otherEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        submitSingleOperation(lock, editorToken, 0, java.util.UUID.randomUUID().toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        submitSingleOperation(lock, editorToken, 1, java.util.UUID.randomUUID().toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.lockHolderSubject").value("editor-1"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/map-revisions/{revisionId}/lock", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken))
                .andExpect(status().isNoContent());

        // 释放后另一个编辑者接手,拿到的是同一个草稿、同一个版本号(2),不是新草稿。
        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + otherEditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revisionId").value(lock.revisionId))
                .andExpect(jsonPath("$.version").value(2));
    }

    @Test
    void concurrentSubmissionsAgainstSameVersionApplyExactlyOne() throws Exception {
        // C1 场景②:5 秒节流自动保存与手动保存同时打到同一个草稿。
        // 没有事务边界 + 行锁时,两个请求会读到同一个 version(0)、双双通过乐观并发
        // 校验、双双写入 edit_operation,而 version 只涨一次——版本冲突检测(这个
        // 模块存在的全部理由)在并发下退化成"尽力而为"。
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        java.util.List<Integer> statuses =
                runConcurrently(
                        () ->
                                submitSingleOperation(
                                                lock,
                                                editorToken,
                                                0,
                                                java.util.UUID.randomUUID().toString())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus(),
                        () ->
                                submitSingleOperation(
                                                lock,
                                                editorToken,
                                                0,
                                                java.util.UUID.randomUUID().toString())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus());

        // 恰好一个成功、一个被判为版本冲突;不允许两个都成功。
        org.assertj.core.api.Assertions.assertThat(statuses).containsExactlyInAnyOrder(200, 409);

        // 版本只涨到 1,且只有一条操作落库(sequence 停在 0)。
        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.version").value(1));
        org.assertj.core.api.Assertions.assertThat(
                        operationRepository
                                .findFirstByRevisionIdOrderBySequenceDesc(
                                        java.util.UUID.fromString(lock.revisionId))
                                .orElseThrow()
                                .getSequence())
                .isZero();
    }

    @Test
    void heartbeatRenewalConcurrentWithSubmitDoesNotRollBackVersion() throws Exception {
        // C1 的同族隐患:取锁端点最后会**整行回写**草稿(含 version)。M1-4 的前端
        // 每 15 秒心跳续期一次、每 5 秒节流提交一次,两者必然会重叠。心跳若读的是
        // 未加锁的快照,就会把提交刚 +1 的 version 覆盖回旧值——版本号倒退,之后
        // 所有 ETag 比较全乱。两边都加行锁后,无论谁先谁后,终值都必须是 1。
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        java.util.List<Integer> statuses =
                runConcurrently(
                        () ->
                                submitSingleOperation(
                                                lock,
                                                editorToken,
                                                0,
                                                java.util.UUID.randomUUID().toString())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus(),
                        () -> acquireLockRaw(sessionId, editorToken).getStatus());

        // 同一持有者续期永远成功;提交也没有竞争对手,两个都应当是 200。
        org.assertj.core.api.Assertions.assertThat(statuses).containsExactly(200, 200);
        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void concurrentFirstLockAcquisitionsDoNotLeakDatabaseErrors() throws Exception {
        // C1 场景④:两个编辑者同时对一个**全新**会话抢锁。此时草稿行还不存在,
        // 无从加行锁,两边都会走"查不到 → 插入"这条路,撞 UNIQUE(session_id)。
        // 修复前:其中一边收到裸的 DataIntegrityViolationException,变成非 ApiError 的 500。
        // 修复后:临界区靠会话行 FOR UPDATE 串行化,结果必须是一个 200、一个 409。
        String sessionId =
                SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String firstEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String secondEditorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");

        java.util.List<Integer> statuses =
                runConcurrently(
                        () -> acquireLockRaw(sessionId, firstEditorToken).getStatus(),
                        () -> acquireLockRaw(sessionId, secondEditorToken).getStatus());

        org.assertj.core.api.Assertions.assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        // 会话状态推进与草稿创建在同一个事务里,不会出现"建了草稿但会话还停在
        // ASSET_INGESTED"的中间态。
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + firstEditorToken))
                .andExpect(jsonPath("$.status").value("EDITING"));
    }

    /**
     * 测试内部小工具:让两个请求尽可能同时发出(用栅栏对齐起跑线),返回两个 HTTP 状态码。
     *
     * <p>断言写成"状态码集合",而不是"哪个线程赢"——调度顺序本来就不确定,
     * 需要钉住的是**结果集合唯一**,这样用例不会 flaky。
     */
    private java.util.List<Integer> runConcurrently(
            java.util.concurrent.Callable<Integer> first,
            java.util.concurrent.Callable<Integer> second)
            throws Exception {
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var firstFuture = pool.submit(() -> { barrier.await(); return first.call(); });
            var secondFuture = pool.submit(() -> { barrier.await(); return second.call(); });
            return java.util.List.of(
                    firstFuture.get(60, java.util.concurrent.TimeUnit.SECONDS),
                    secondFuture.get(60, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** 测试内部小工具:发起取锁请求并返回原始响应(并发用例要拿状态码,不能直接解析响应体)。 */
    private org.springframework.mock.web.MockHttpServletResponse acquireLockRaw(
            String sessionId, String token) throws Exception {
        return mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + token))
                .andReturn()
                .getResponse();
    }

    /** 测试内部小工具:提交单条操作,返回 ResultActions 供调用方追加断言。 */
    private org.springframework.test.web.servlet.ResultActions submitSingleOperation(
            AcquiredLock lock, String token, long expectedVersion, String operationId)
            throws Exception {
        return mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/operations", lock.revisionId)
                .header("Authorization", "Bearer " + token)
                .header("X-Lock-Token", lock.lockToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"expectedVersion":%d,"operations":[
                          {"operationId":"%s","type":"NOOP","payload":{}}
                        ]}
                        """.formatted(expectedVersion, operationId)));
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
