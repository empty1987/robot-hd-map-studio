package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import com.hdmapstudio.studioapi.validation.BuildResponse;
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
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ApprovalRepository 集成测试(M3-A Task 4,真实 PostGIS)。
 *
 * <p>map_package_id 是外键,故走完整 API 链路(SessionFixtures → manifestUri →
 * lock → validate → build)拿真实包 ID,装配照抄 MapPackageRepositoryTest。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ApprovalRepositoryTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApprovalRepository approvalRepository;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 绿桩:manifest 带合法 bbox;validate 返回空 issues → PASSED;build 返回成功。 */
    @BeforeEach
    void stubDefaults() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0)));
        lenient().when(manifestService.readManifest(any())).thenReturn(m);
        lenient().when(mapWorkerClient.validate(any()))
                .thenReturn(new MapWorkerResponse(List.of(),
                        new MapWorkerResponse.Summary(0, 0, Map.of())));
        lenient().when(mapWorkerClient.build(any()))
                .thenReturn(new BuildResponse(
                        "s3://lanelet2/fixture/snap.osm", "a".repeat(64), List.of()));
    }

    /** 走完整链路建出真实候选包,返回其 map_package.id。 */
    private UUID createRealMapPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        // fixture 资产无 manifestUri,补一个(真实读取已被 mock 接管)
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

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        String validateBody = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String validationRunId = objectMapper.readTree(validateBody).get("id").asText();

        String buildBody = mockMvc.perform(
                        post("/api/v1/validation-runs/{runId}/build", validationRunId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(buildBody).get("id").asText());
    }

    private ApprovalEntity newApproval(UUID packageId, String decision, boolean superseded) {
        var e = new ApprovalEntity();
        e.setId(UUID.randomUUID());
        e.setMapPackageId(packageId);
        e.setDecision(decision);
        e.setDecidedBy("deployment-manager-1");
        e.setDecidedAt(Instant.now());
        e.setSuperseded(superseded);
        e.setCreatedAt(Instant.now());
        if ("APPROVED".equals(decision)) {
            e.setManifestJson("{\"schemaVersion\":\"1.0\"}");
            e.setSignature("c2ln");
            e.setSigningKeyId("test");
        } else {
            e.setReason("通道走向不对");
        }
        return e;
    }

    @Test
    void findEffective_returnsOnlyNonSupersededRow() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));    // 历史行
        var effective = newApproval(pkgId, "APPROVED", false);
        approvalRepository.save(effective);

        var found = approvalRepository.findByMapPackageIdAndSupersededFalse(pkgId);

        assertThat(found).isPresent();
        assertThat(found.get().getId()).isEqualTo(effective.getId());
        assertThat(found.get().getDecision()).isEqualTo("APPROVED");
    }

    /** 部分唯一索引:同一包不允许出现两条生效决议(并发审批的防线)。 */
    @Test
    void save_violatesUniqueIndex_whenSecondEffectiveRowInserted() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "APPROVED", false));

        assertThatThrownBy(() -> approvalRepository.save(newApproval(pkgId, "REJECTED", false)))
                // Spring Data JDBC 把底层约束违约(DataAccessException 族,如 DuplicateKeyException /
                // DataIntegrityViolationException)包装进 DbActionExecutionException(继承 RuntimeException)
                // 后抛出,故断言 cause 才是底层 DB 约束语义异常。
                .hasCauseInstanceOf(DataAccessException.class);
    }

    /** 部分索引只约束生效行:历史行可以有任意多条。 */
    @Test
    void save_allowsMultipleSupersededRows() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));
        approvalRepository.save(newApproval(pkgId, "APPROVED", true));
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));

        assertThat(approvalRepository.findByMapPackageIdOrderByDecidedAtDesc(pkgId)).hasSize(3);
    }

    /** CHECK 约束:REJECTED 不得携带签名。 */
    @Test
    void save_violatesCheckConstraint_whenRejectedCarriesSignature() throws Exception {
        UUID pkgId = createRealMapPackage();
        var bad = newApproval(pkgId, "REJECTED", false);
        bad.setSignature("c2ln");        // 违反 ck_map_approval_decision

        assertThatThrownBy(() -> approvalRepository.save(bad))
                // Spring Data JDBC 把底层约束违约(DataAccessException 族,如 DuplicateKeyException /
                // DataIntegrityViolationException)包装进 DbActionExecutionException(继承 RuntimeException)
                // 后抛出,故断言 cause 才是底层 DB 约束语义异常。
                .hasCauseInstanceOf(DataAccessException.class);
    }

    /** CHECK 约束:APPROVED 必须携带 manifest/signature/keyId。 */
    @Test
    void save_violatesCheckConstraint_whenApprovedLacksSignature() throws Exception {
        UUID pkgId = createRealMapPackage();
        var bad = newApproval(pkgId, "APPROVED", false);
        bad.setSignature(null);          // 违反 ck_map_approval_decision

        assertThatThrownBy(() -> approvalRepository.save(bad))
                // Spring Data JDBC 把底层约束违约(DataAccessException 族,如 DuplicateKeyException /
                // DataIntegrityViolationException)包装进 DbActionExecutionException(继承 RuntimeException)
                // 后抛出,故断言 cause 才是底层 DB 约束语义异常。
                .hasCauseInstanceOf(DataAccessException.class);
    }
}
