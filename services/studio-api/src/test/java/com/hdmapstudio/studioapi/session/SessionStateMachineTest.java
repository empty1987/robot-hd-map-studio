package com.hdmapstudio.studioapi.session;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import com.hdmapstudio.studioapi.security.JwtService;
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
 * 会话状态机推进的幂等性与前置守卫测试(M3-A Task 5)。
 *
 * <p>核心约束:每个推进方法只在处于期望前置状态时才写,否则静默跳过
 * ——照抄既有 markEditingStarted 的形状,让重复调用与乱序调用都安全。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SessionStateMachineTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private SessionService sessionService;
    @Autowired private MapSessionRepository sessionRepository;

    /**
     * 造一个处于指定状态的会话,返回 sessionId。
     *
     * <p>先用 SessionFixtures 建出真实会话(状态 ASSET_INGESTED),再直接改 status
     * 落库——本测试验证的是状态推进方法本身,不必走完整业务链路到达每个状态。
     */
    private UUID createSessionInStatus(String status) throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(
                mockMvc, jwtService, objectMapper);
        UUID id = UUID.fromString(sessionId);
        var entity = sessionRepository.findById(id).orElseThrow();
        entity.setStatus(status);
        sessionRepository.save(entity);
        return id;
    }

    private String statusOf(UUID sessionId) {
        return sessionRepository.findById(sessionId).orElseThrow().getStatus();
    }

    @Test
    void markValidating_advancesFromEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markValidating(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.VALIDATING.getValue());
    }

    @Test
    void markValidating_isNoOp_whenNotEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.ASSET_INGESTED.getValue());

        sessionService.markValidating(id);   // 不得抛异常

        assertThat(statusOf(id)).isEqualTo(SessionStatus.ASSET_INGESTED.getValue());
    }

    @Test
    void markValidating_isIdempotent_whenAlreadyValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markValidating(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.VALIDATING.getValue());
    }

    /** 校验 BLOCKED 回退——不实现这条,会话会永久卡在 VALIDATING 导致状态机自锁。 */
    @Test
    void markValidationBlocked_returnsToEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markValidationBlocked(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void markValidationBlocked_isNoOp_whenNotValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markValidationBlocked(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void markReadyForApproval_advancesFromValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markReadyForApproval(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.READY_FOR_APPROVAL.getValue());
    }

    /** D-FSM-7:发布失败后可重新走校验/构建/审批,markReadyForApproval 放宽接受 FAILED。 */
    @Test
    void markReadyForApproval_alsoAcceptsFailed() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.FAILED.getValue());

        sessionService.markReadyForApproval(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.READY_FOR_APPROVAL.getValue());
    }

    @Test
    void markApproved_advancesFromReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.READY_FOR_APPROVAL.getValue());

        sessionService.markApproved(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.APPROVED.getValue());
    }

    @Test
    void markApproved_isNoOp_whenNotReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markApproved(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    // ===== M3-B 发布状态机三推进点(D-FSM-5/6/7)=====

    /** D-FSM-5:APPROVED → DEPLOYING(release-agent 触发成功后由 DeploymentService 调用)。 */
    @Test
    void markDeploying_advancesFromApproved() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.APPROVED.getValue());

        sessionService.markDeploying(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.DEPLOYING.getValue());
    }

    /** D-FSM-5:非 APPROVED 时静默跳过,不抛异常(幂等 + 前置守卫)。 */
    @Test
    void markDeploying_skipsWhenNotApproved() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markDeploying(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    /** D-FSM-6:DEPLOYING → DELIVERED(收到 SUCCESS 回执)。 */
    @Test
    void markDelivered_advancesFromDeploying() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.DEPLOYING.getValue());

        sessionService.markDelivered(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.DELIVERED.getValue());
    }

    /** D-FSM-7:DEPLOYING → FAILED(收到失败回执或超时判定;ROLLBACK_REQUESTED 不在会话侧持久化)。 */
    @Test
    void markFailed_advancesFromDeploying() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.DEPLOYING.getValue());

        sessionService.markFailed(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.FAILED.getValue());
    }

    /** 放宽后的 markEditingStarted:被拒后工程师重新取锁能回到 EDITING。 */
    @Test
    void markEditingStarted_alsoAcceptsReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.READY_FOR_APPROVAL.getValue());

        sessionService.markEditingStarted(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void getProjectContext_returnsRobotModelAndCoordinateBaseline() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        var ctx = sessionService.getProjectContext(id);

        assertThat(ctx.projectId()).isNotNull();
        assertThat(ctx.robotModel()).isNotBlank();
        assertThat(ctx.srid()).isPositive();
    }
}
