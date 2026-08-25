package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
 * ApprovalModule 端到端集成测试(M3-A Task 7,真实 PostGIS)。
 *
 * <p>链路:SessionFixtures → lock → features → validate → build → approve。
 * 建链路方式照抄 PackageApiIntegrationTest(含 @MockBean MapWorkerClient 的绿桩)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ApprovalApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApprovalRepository approvalRepository;
    @Autowired private SigningKeyProvider signingKeyProvider;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 绿桩:validate 与 build 都返回成功(两个都要桩,漏一个链路就断)。 */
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

    /** 建包结果:包 ID 与其所属会话 ID(会话状态断言需要后者)。 */
    private record BuiltPackage(UUID packageId, String sessionId, String pointCloudSha256) {}

    /**
     * 走完整链路建出真实候选包,返回其 id。
     *
     * <p>与 Task 4 的 ApprovalRepositoryTest.createRealMapPackage 同一实现——
     * 两个测试类各自持有一份是可接受的(测试夹具不强求 DRY);若实施者愿意,
     * 可提取到 {@code support/PackageFixtures} 供两处复用。
     */
    private BuiltPackage buildPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(
                mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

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
        String runId = objectMapper.readTree(validateBody).get("id").asText();

        String buildBody = mockMvc.perform(
                        post("/api/v1/validation-runs/{runId}/build", runId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new BuiltPackage(
                UUID.fromString(objectMapper.readTree(buildBody).get("id").asText()),
                sessionId,
                // 包响应的 pointCloudSha256 从资产 sha256 复制(M2-6 已精确断言此复制关系),
                // 作为哈希链对照源:manifest 的 pointCloudSha256 应与之相等,证明 manifest
                // 从包行读值而非快照自报——哈希链第 4 环端到端贯通。
                objectMapper.readTree(buildBody).get("pointCloudSha256").asText());
    }

    /** 只要包 ID 时的便捷包装。 */
    private UUID buildPackageAndGetId() throws Exception {
        return buildPackage().packageId();
    }

    @Test
    void deploymentManagerApprovesAndGetsVerifiableSignature() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        String body = mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.decidedBy").value("dm-1"))
                .andExpect(jsonPath("$.signature").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        // 签名必须能用配置的公钥验通过 —— 这是 M3-B 验签方的前置保证
        var node = objectMapper.readTree(body);
        String manifestJson = objectMapper.writeValueAsString(node.get("manifest"));
        // 注意:响应里的 manifest 是重新序列化的,可能与被签原文字节不同。
        // 正确验签对象是库里的 manifest_json 原文 —— 从 approvalRepository 取:
        var stored = approvalRepository.findByMapPackageIdAndSupersededFalse(pkgId).orElseThrow();
        assertThat(ManifestSigner.verify(
                stored.getManifestJson(), stored.getSignature(), signingKeyProvider.getPublicKey()))
                .isTrue();
    }

    /**
     * 哈希链贯通:manifest 的 pointCloudSha256 必须等于资产 sha256(spec 9.3 末行)。
     *
     * <p>断言方式:manifest.pointCloudSha256 == 包响应的 pointCloudSha256。后者从资产
     * sha256 复制(M2-6 {@code build_returnsReadyPackageWithHashChainFromAsset} 已精确
     * 断言此复制关系),故相等即等价于"== 资产 sha256";且证明 manifest 从包行读值
     * 而非快照自报。仅断言"非空"无法防回归(若误改为从快照读取,非空仍通过)。
     */
    @Test
    void approvedManifestCarriesFullHashChain() throws Exception {
        BuiltPackage built = buildPackage();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + built.packageId() + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                // 哈希链核心断言:manifest.pointCloudSha256 == 包行值(资产 sha256 副本)
                .andExpect(jsonPath("$.manifest.pointCloudSha256").value(built.pointCloudSha256()))
                .andExpect(jsonPath("$.manifest.lanelet2Sha256").isNotEmpty())
                .andExpect(jsonPath("$.manifest.robotModel").isNotEmpty())
                // M3-B:schemaVersion 升至 1.1 并写入 autowareCompatibility 占位值(spec 3.3)
                .andExpect(jsonPath("$.manifest.schemaVersion").value("1.1"))
                .andExpect(jsonPath("$.manifest.autowareCompatibility").value("autoware.universe 1.0-mvp"));
    }

    /** 批准后会话推进到 APPROVED —— 状态机末环的端到端证明。 */
    @Test
    void sessionAdvancesToApprovedAfterApproval() throws Exception {
        BuiltPackage built = buildPackage();
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        // 构建成功后会话应已是 READY_FOR_APPROVAL(Task 5 的推进点)
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY_FOR_APPROVAL"));

        mockMvc.perform(post("/api/v1/map-packages/{id}/approval", built.packageId())
                        .header("Authorization", "Bearer " + dmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void mapEditorCannotApprove() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void mapEditorCannotReadApprovalSummary() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        UUID pkgId = buildPackageAndGetId();

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void summaryApprovableMatchesActualDecideOutcome() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvable").value(true))
                .andExpect(jsonPath("$.blockingCount").value(0));

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk());
    }

    /** 改判:拒绝后直接批准同一个包,不需要重跑 validate/build。 */
    @Test
    void rejectedPackageCanBeApprovedWithoutRebuild() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\",\"reason\":\"通道走向不对\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("REJECTED"));

        // 同一个包,直接改判批准
        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.signature").isNotEmpty());

        // 历史保留:两条记录,一条 superseded
        assertThat(approvalRepository.findByMapPackageIdOrderByDecidedAtDesc(pkgId)).hasSize(2);
    }

    @Test
    void rejectWithoutReasonReturns400() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("APPROVAL_REASON_REQUIRED"));
    }
}
