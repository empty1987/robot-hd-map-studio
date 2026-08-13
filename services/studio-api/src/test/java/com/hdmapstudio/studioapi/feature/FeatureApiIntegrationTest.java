package com.hdmapstudio.studioapi.feature;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * FeatureModule 端到端集成测试(M1-2)。
 *
 * <p>覆盖 CLAUDE.md 要求的三类场景:空间几何约束(结构性部分)、软删除、关系完整性,
 * 以及本模块特有的幂等/ID冲突判定、原子性、与 RevisionModule 的锁/版本集成。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class FeatureApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private SemanticFeatureRepository featureRepository;

    @Test
    void creatingChannelWithValidPayloadSucceedsAndIsQueryable() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        String featureId = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2.5,
                                                  "speedLimitKph":5,"enabled":true}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(1));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(featureId))
                .andExpect(jsonPath("$[0].featureType").value("CHANNEL"))
                .andExpect(jsonPath("$[0].properties.widthMeters").value(2.5));
    }

    @Test
    void creatingFeatureWithMissingRequiredPropertyReturns400AndAppliesNothing() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","enabled":true}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void resubmittingSameCreateFeatureOperationIsIdempotent() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID operationId = UUID.randomUUID();
        UUID featureId = UUID.randomUUID();
        String body = """
                {"expectedVersion":0,"operations":[
                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                    "featureId":"%s","featureType":"WAYPOINT",
                    "geometry":{"type":"Point","coordinates":[1,2,0.5]},
                    "properties":{"taskType":"PATROL_POINT","label":"gate-1","headingDeg":90}
                  }}
                ]}
                """.formatted(operationId, featureId);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 同一 operationId 重试:静默成功,不产生重复对象。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.appliedCount").value(0));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void reusingFeatureIdUnderDifferentOperationIdReturnsFeatureConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[1,2,0.5]},
                                    "properties":{"taskType":"PATROL_POINT","label":"gate-1","headingDeg":90}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        // 不同 operationId 复用同一 featureId:409 拒绝,不覆盖已存在内容。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[9,9,0.5]},
                                    "properties":{"taskType":"PATROL_POINT","label":"other","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FEATURE_CONFLICT"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$[0].properties.label").value("gate-1"));
    }

    @Test
    void deletingFeatureCascadesToItsRelations() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureA = UUID.randomUUID();
        UUID featureB = UUID.randomUUID();
        UUID relationId = UUID.randomUUID();

        // 同一批里创建两个对象 + 它们之间的连通关系。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[5,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2,
                                                  "speedLimitKph":5,"enabled":true}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"CHANNEL",
                                    "geometry":{"type":"LineString","coordinates":[[5,0,0],[10,0,0]]},
                                    "properties":{"direction":"BIDIRECTIONAL","widthMeters":2,
                                                  "speedLimitKph":5,"enabled":true}
                                  }},
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureA,
                                UUID.randomUUID(), featureB,
                                UUID.randomUUID(), relationId, featureA, featureB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedCount").value(3));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/relations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1));

        // 删除 featureA:引用它的关系应级联软删除。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(UUID.randomUUID(), featureA)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/relations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.length()").value(1)); // 只剩 featureB
    }

    @Test
    void creatingRelationReferencingFeatureFromAnotherRevisionIsRejected() throws Exception {
        String sessionA = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String sessionB = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lockA = acquireLock(sessionA, editorToken);
        var lockB = acquireLock(sessionB, editorToken);
        UUID featureInA = UUID.randomUUID();
        UUID featureInB = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockA.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockA.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureInA)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockB.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockB.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"b","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureInB,
                                UUID.randomUUID(), UUID.randomUUID(), featureInA, featureInB)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }

    @Test
    void batchWithOneInvalidOperationRollsBackEntireBatch() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID validFeature = UUID.randomUUID();
        UUID invalidFeature = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"ok","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT"}
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), validFeature, UUID.randomUUID(), invalidFeature)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void submittingFeatureOperationsWithoutValidLockReturnsLockConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOCK_CONFLICT"));
    }

    @Test
    void submittingFeatureOperationsWithStaleExpectedVersionReturnsRevisionConflict() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        // FeatureService.submitFeatureOperations 只是 RevisionService.submitOperations
        // 的一层薄封装,REVISION_CONFLICT 的完整场景已经在 RevisionApiIntegrationTest
        // 里覆盖过;这里只需确认 FeatureModule 的接线没有破坏这个行为
        // (比如错误地吞掉异常、或者在校验版本号之前就已经写入了数据)。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":99,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void creatingRelationReferencingNonExistentFeatureIsRejected() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), UUID.randomUUID(),
                                UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }

    @Test
    void creatingRelationReferencingSoftDeletedFeatureIsRejected() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureA = UUID.randomUUID();
        UUID featureB = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"a","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"WAYPOINT",
                                    "geometry":{"type":"Point","coordinates":[1,1,0]},
                                    "properties":{"taskType":"PATROL_POINT","label":"b","headingDeg":0}
                                  }},
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(
                                UUID.randomUUID(), featureA,
                                UUID.randomUUID(), featureB,
                                UUID.randomUUID(), featureA)))
                .andExpect(status().isOk());

        // featureA 已软删除,拿它建关系应该被拒绝,而不是静默建出一条指向
        // 已删除对象的关系。
        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"CREATE_RELATION","payload":{
                                    "relationId":"%s","relationType":"CONNECTS",
                                    "fromFeatureId":"%s","toFeatureId":"%s"
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID(), featureA, featureB)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FEATURE_VALIDATION_ERROR"));
    }

    @Test
    void deletedFeatureIsExcludedFromListingButRowStillExistsWithDeletedAtSet() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lock = acquireLock(sessionId, editorToken);
        UUID featureId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"DOCK",
                                    "geometry":{"type":"Point","coordinates":[0,0,0]},
                                    "properties":{"dockType":"CHARGING","headingDeg":0,"clearanceMeters":1}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lock.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":1,"operations":[
                                  {"operationId":"%s","type":"DELETE_FEATURE","payload":{"featureId":"%s"}}
                                ]}
                                """.formatted(UUID.randomUUID(), featureId)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lock.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());

        // 光凭 API 查不到不足以证明"软删除"而非"物理删除"——直接查仓储确认
        // 物理记录仍在、deleted_at 确实被打上了时间戳。
        SemanticFeatureEntity entity = featureRepository.findById(featureId).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(entity.getDeletedAt()).isNotNull();
    }

    @Test
    void featuresInOneRevisionAreNotVisibleFromAnotherRevision() throws Exception {
        String sessionA = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String sessionB = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        var lockA = acquireLock(sessionA, editorToken);
        var lockB = acquireLock(sessionB, editorToken);

        mockMvc.perform(post("/api/v1/map-revisions/{revisionId}/feature-operations", lockA.revisionId)
                        .header("Authorization", "Bearer " + editorToken)
                        .header("X-Lock-Token", lockA.lockToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion":0,"operations":[
                                  {"operationId":"%s","type":"CREATE_FEATURE","payload":{
                                    "featureId":"%s","featureType":"FACILITY",
                                    "geometry":{"type":"LineString","coordinates":[[0,0,0],[1,0,0]]},
                                    "properties":{"facilityType":"STOP_LINE","riskLevel":"LOW"}
                                  }}
                                ]}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-revisions/{revisionId}/features", lockB.revisionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$").isEmpty());
    }

    /** 测试内部小工具:获取锁并把 revisionId/lockToken 一起返回。 */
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
