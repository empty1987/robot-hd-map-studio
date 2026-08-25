package com.hdmapstudio.studioapi.deployment;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * DeploymentModule 端到端集成测试(M3-B Task 8,真实 PostGIS)。
 *
 * <p>链路:SessionFixtures → lock → validate → build → approve → createDeploymentJob →
 * 回执(SUCCESS/LOAD_FAILED/TIMEOUT)。建链路方式照抄 {@link
 * com.hdmapstudio.studioapi.approval.ApprovalApiIntegrationTest} 的 buildPackage 辅助
 * (含 @MockBean MapWorkerClient/ManifestService 绿桩),新增 {@code @MockBean ReleaseAgentClient}
 * 桩 triggerDeploy(默认返回 true=接受请求,工单进 DEPLOYING)。
 *
 * <p>超时测试不依赖真实 @Scheduled:直接 @Autowired DeploymentService 手动调
 * {@link DeploymentService#scanTimeouts()},并先用 JdbcTemplate 把工单 triggered_at
 * 改为过去(now - 120s)使其落入超时窗口。
 *
 * <p>角色说明:ROBOT_GATEWAY 角色完全支持——JwtService 对角色无白名单,
 * JwtAuthenticationFilter 给角色加 {@code ROLE_} 前缀,使
 * {@code @PreAuthorize("hasRole('ROBOT_GATEWAY')")} 放行(SessionFixtures 登记资产时已用该角色)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class DeploymentApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DeploymentService deploymentService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DeploymentJobRepository deploymentJobRepository;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;
    @MockBean private ReleaseAgentClient releaseAgentClient;

    /** 绿桩:validate 与 build 都返回成功;release-agent trigger 默认接受(工单进 DEPLOYING)。 */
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
        // 默认 trigger 成功:工单 CREATED→DEPLOYING,会话 APPROVED→DEPLOYING
        lenient().when(releaseAgentClient.triggerDeploy(any())).thenReturn(true);
    }

    /** 建包结果:包 ID 与其所属会话 ID(会话状态断言需要后者)。 */
    private record BuiltPackage(UUID packageId, String sessionId, String pointCloudSha256) {}

    /**
     * 走完整链路建出真实候选包,返回其 id。
     *
     * <p>实现照抄 ApprovalApiIntegrationTest.buildPackage(测试夹具不强求 DRY,
     * 两处各自持有一份可接受)。链路:建会话+资产 → 登记资产 manifest → 锁草稿
     * → validate → build → 返回候选包。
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
                objectMapper.readTree(buildBody).get("pointCloudSha256").asText());
    }

    /** 审批通过:会话 READY_FOR_APPROVAL → APPROVED,产出已签名 manifest。 */
    private void approve(UUID packageId) throws Exception {
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(post("/api/v1/map-packages/{id}/approval", packageId)
                        .header("Authorization", "Bearer " + dmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk());
    }

    /** 建单并触发发布,返回工单 ID。前置:包已审批。 */
    private UUID createDeploymentJob(UUID packageId) throws Exception {
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        String body = mockMvc.perform(post("/api/v1/deployment-jobs")
                        .header("Authorization", "Bearer " + dmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mapPackageId\":\"" + packageId + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(body).get("id").asText());
    }

    /** 以 ROBOT_GATEWAY 身份回传发布回执。 */
    private void reportReceipt(UUID jobId, String result, String payloadJson) throws Exception {
        String gatewayToken = JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
        String body = "{\"deploymentJobId\":\"" + jobId + "\",\"result\":\"" + result + "\"";
        if (payloadJson != null) {
            body += ",\"payload\":" + payloadJson;
        }
        body += "}";
        mockMvc.perform(post("/api/v1/gateway/deployment-receipts")
                        .header("Authorization", "Bearer " + gatewayToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    /** 建包并审批,返回已审批的包(发布前置)。 */
    private BuiltPackage buildAndApprovePackage() throws Exception {
        BuiltPackage built = buildPackage();
        approve(built.packageId());
        return built;
    }

    // ===================== 测试用例 =====================

    /**
     * 全链路成功路径:建包 → 审批 → 建单(trigger 成功)→ SUCCESS 回执
     * → 工单 DELIVERED + 会话 DELIVERED + current 指向候选包。
     */
    @Test
    void deploymentManagerDeploysAndGetsDelivered() throws Exception {
        BuiltPackage built = buildAndApprovePackage();
        UUID jobId = createDeploymentJob(built.packageId());

        // 建单后工单应处于 DEPLOYING(trigger 桩返回 true)
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEPLOYING"));

        // ROBOT_GATEWAY 回传 SUCCESS 回执
        reportReceipt(jobId, "SUCCESS", "{\"autoware\":\"loaded\"}");

        // 工单 DELIVERED + current 指向候选包
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.currentStablePackageId").value(built.packageId().toString()));

        // 会话推进到 DELIVERED(状态机末环)
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));
    }

    /**
     * 蓝图验收剧本:加载失败 → 自动回滚 → 工单 FAILED + current 指回 previous
     * (首次发布 previous NULL → current NULL)+ 会话 FAILED + 回执原文落库。
     */
    @Test
    void loadFailureTriggersAutomaticRollback() throws Exception {
        BuiltPackage built = buildAndApprovePackage();
        UUID jobId = createDeploymentJob(built.packageId());

        // 回传 LOAD_FAILED 回执
        reportReceipt(jobId, "LOAD_FAILED", "{\"autoware\":\"load_failed\",\"reason\":\"osm 解析失败\"}");

        // 工单 FAILED + current 回滚到 previous(首次发布 previous NULL → current NULL)
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.result").value("LOAD_FAILED"))
                .andExpect(jsonPath("$.currentStablePackageId").doesNotExist());

        // 会话 FAILED
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));

        // 回执原文落库(审计可追溯)
        DeploymentJobEntity stored = deploymentJobRepository.findById(jobId).orElseThrow();
        assertThat(stored.getReceiptPayload()).contains("load_failed");
        assertThat(stored.getReceiptPayload()).contains("osm 解析失败");
    }

    /**
     * 超时兜底(spec 7.3):建单进 DEPLOYING 后不回执,把 triggered_at 改到 120s 前,
     * 手动调 scanTimeouts → 工单 FAILED(TIMEOUT)+ 会话 FAILED。
     *
     * <p>不依赖真实 @Scheduled:直接调 DeploymentService.scanTimeouts()。
     */
    @Test
    void timeoutJobIsMarkedFailed() throws Exception {
        BuiltPackage built = buildAndApprovePackage();
        UUID jobId = createDeploymentJob(built.packageId());

        // 把 triggered_at 改到 120s 前,使其落入超时窗口(now - 60s)
        jdbcTemplate.update(
                "UPDATE deployment_job SET triggered_at = now() - interval '120 seconds' WHERE id = ?",
                jobId);

        // 手动触发超时扫描(不等真实 @Scheduled)
        deploymentService.scanTimeouts();

        // 工单 FAILED + result=TIMEOUT
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.result").value("TIMEOUT"));

        // 会话 FAILED
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
    }

    /** 权限:MAP_EDITOR 无权建单 → 403。 */
    @Test
    void mapEditorCannotCreateDeploymentJob() throws Exception {
        UUID packageId = buildPackage().packageId();
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/deployment-jobs")
                        .header("Authorization", "Bearer " + editorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mapPackageId\":\"" + packageId + "\"}"))
                .andExpect(status().isForbidden());
    }

    /**
     * 回执端点鉴权:ROBOT_GATEWAY 角色可调(Spec 9.3)。
     *
     * <p>用 ROBOT_GATEWAY token 对已建工单报 SUCCESS → 200 + 工单 DELIVERED,
     * 证明角色正确放行(而非 403)。
     */
    @Test
    void robotGatewayCanReportReceipt() throws Exception {
        BuiltPackage built = buildAndApprovePackage();
        UUID jobId = createDeploymentJob(built.packageId());

        // ROBOT_GATEWAY token 调回执端点 → 200(非 403)
        reportReceipt(jobId, "SUCCESS", "{\"autoware\":\"ok\"}");

        // 工单推进到 DELIVERED,证明回执被正确处理
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));
    }

    /** 权限:无令牌 → 401(建单端点 + 回执端点)。 */
    @Test
    void unauthenticatedRejected() throws Exception {
        UUID packageId = buildPackage().packageId();

        mockMvc.perform(post("/api/v1/deployment-jobs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mapPackageId\":\"" + packageId + "\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/gateway/deployment-receipts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deploymentJobId\":\"" + UUID.randomUUID() + "\",\"result\":\"SUCCESS\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * 回执幂等(裁决 R1):同一回执调两次 → 第二次静默返回,不改变终态。
     *
     * <p>工单已 DELIVERED 后再报一次(甚至报矛盾结果 LOAD_FAILED)→ 仍 DELIVERED,
     * 证明幂等命中而非重复处理。
     */
    @Test
    void duplicateReceiptIsIdempotent() throws Exception {
        BuiltPackage built = buildAndApprovePackage();
        UUID jobId = createDeploymentJob(built.packageId());

        // 第一次 SUCCESS → 工单 DELIVERED
        reportReceipt(jobId, "SUCCESS", "{\"autoware\":\"loaded\"}");
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        // 第二次回执(矛盾的 LOAD_FAILED)→ 幂等静默返回,工单仍 DELIVERED
        reportReceipt(jobId, "LOAD_FAILED", "{\"autoware\":\"late_failure\"}");
        mockMvc.perform(get("/api/v1/deployment-jobs/{id}", jobId)
                        .header("Authorization", "Bearer " + dmToken))
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.result").value("SUCCESS"));

        // 会话也保持 DELIVERED(未被第二次回执污染)
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.status").value("DELIVERED"));
    }

    /**
     * 门禁 2:无 APPROVED 决议即建单 → 409 DEPLOYMENT_NOT_ALLOWED。
     *
     * <p>包已 READY 但未审批 → approval 无 APPROVED 生效行 → 门禁拦截。
     */
    @Test
    void cannotDeployWithoutApprovedDecision() throws Exception {
        UUID packageId = buildPackage().packageId();
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/deployment-jobs")
                        .header("Authorization", "Bearer " + dmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mapPackageId\":\"" + packageId + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEPLOYMENT_NOT_ALLOWED"));
    }
}
