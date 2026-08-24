package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ApprovalRequest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import com.hdmapstudio.studioapi.mappackage.MapPackageEntity;
import com.hdmapstudio.studioapi.mappackage.MapPackageRepository;
import com.hdmapstudio.studioapi.contracts.MapRevision;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import com.hdmapstudio.studioapi.validation.ValidationRunEntity;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * ApprovalService 单元测试(M3-A Task 6)。
 *
 * <p>覆盖四道门禁、幂等、改判、拒绝路径与系统故障不落库。
 * 装配照抄 PackageServiceTest:@Mock 字段 + 手动 new 构造 + 共享 stub helper。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalServiceTest {

    @Mock private ApprovalRepository approvalRepository;
    @Mock private MapPackageRepository packageRepository;
    @Mock private ValidationRunRepository validationRunRepository;
    @Mock private RevisionService revisionService;
    @Mock private SessionService sessionService;
    @Mock private ManifestSigner manifestSigner;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private UUID packageId;
    private UUID revisionId;
    private UUID validationRunId;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        packageId = UUID.randomUUID();
        revisionId = UUID.randomUUID();
        validationRunId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
    }

    private ApprovalService newService() {
        return new ApprovalService(approvalRepository, packageRepository, validationRunRepository,
                revisionService, sessionService, manifestSigner, objectMapper);
    }

    /** 造一个 READY 包(哈希链完整);lanelet2Sha256 传 null 可模拟哈希链缺失。 */
    private MapPackageEntity pkg(String status, String lanelet2Sha256) {
        var p = new MapPackageEntity();
        p.setId(packageId);
        p.setValidationRunId(validationRunId);
        p.setRevisionId(revisionId);
        p.setStatus(status);
        p.setPointCloudSha256("c".repeat(64));
        p.setLanelet2Sha256(lanelet2Sha256);
        p.setRuleSetVersion("2026.1");
        p.setCreatedAt(Instant.now());
        return p;
    }

    /**
     * 基础装配:一次性设置 package/validation/session/revision 四层 stub,不互相覆盖。
     *
     * <p>brief 原始 helper 里 stubValidationStatus/stubSessionStatus 会重新 stub
     * packageRepository 为 READY,把 stubPackageStatus("FAILED") 等覆盖掉——这是
     * helper bug。改为每个公共 helper 调本方法设完整上下文,只改自己要测的那个维度。
     */
    private void stubContext(String pkgStatus, String lanelet2Sha,
                             String validationStatus, String sessionStatus) {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg(pkgStatus, lanelet2Sha)));
        lenient().when(validationRunRepository.findById(validationRunId))
                .thenReturn(Optional.of(new ValidationRunEntity(
                        validationRunId, revisionId, UUID.randomUUID(),
                        "2026.1", validationStatus, null, Instant.now(), Instant.now())));
        var rev = new MapRevision();
        rev.setId(revisionId);
        rev.setSessionId(sessionId);
        lenient().when(revisionService.getRevisionOrThrow(revisionId)).thenReturn(rev);
        var session = new MapSession();
        session.setId(sessionId);
        session.setStatus(SessionStatus.fromValue(sessionStatus));
        lenient().when(sessionService.getSessionOrThrow(sessionId)).thenReturn(session);
        lenient().when(sessionService.getProjectContext(sessionId))
                .thenReturn(new SessionService.SessionProjectContext(
                        UUID.randomUUID(), "security-rover-v1", 32650, 1.0, 2.0, 3.0));
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.empty());
    }

    /**
     * 共享装配:四道门禁全过 + 无既有决议 + 签名可用。
     *
     * <p>用 lenient() 因为部分测试(如 REJECTED 路径)不会走到签名桩。
     */
    private void stubApprovableContext() {
        stubContext("READY", "a".repeat(64), "PASSED", "READY_FOR_APPROVAL");
        lenient().when(manifestSigner.sign(any()))
                .thenReturn(new ManifestSigner.SignedManifest(
                        "{\"schemaVersion\":\"1.0\"}", "c2ln", "test"));
    }

    private void stubPackageStatus(String status) {
        stubContext(status, "a".repeat(64), "PASSED", "READY_FOR_APPROVAL");
    }

    private void stubPackageLanelet2Sha256(String sha) {
        stubContext("READY", sha, "PASSED", "READY_FOR_APPROVAL");
    }

    private void stubValidationStatus(String status) {
        stubContext("READY", "a".repeat(64), status, "READY_FOR_APPROVAL");
    }

    private void stubSessionStatus(String status) {
        stubContext("READY", "a".repeat(64), "PASSED", status);
    }

    /** 造一条既有生效决议(幂等与改判测试用)。 */
    private void stubExistingEffectiveDecision(String decision) {
        var e = new ApprovalEntity();
        e.setId(UUID.randomUUID());
        e.setMapPackageId(packageId);
        e.setDecision(decision);
        e.setDecidedBy("dm-0");
        e.setDecidedAt(Instant.now());
        e.setSuperseded(false);
        e.setCreatedAt(Instant.now());
        if ("APPROVED".equals(decision)) {
            e.setManifestJson("{\"schemaVersion\":\"1.0\"}");
            e.setSignature("c2ln");
            e.setSigningKeyId("test");
        } else {
            e.setReason("旧的拒绝理由");
        }
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.of(e));
    }

    /** 让签名抛 SIGNING_KEY_UNAVAILABLE(用 doThrow 语法,避免 Mockito when() 陷阱)。 */
    private void stubSigningFailure() {
        org.mockito.Mockito.doThrow(new ApiException(
                        ErrorCode.SIGNING_KEY_UNAVAILABLE,
                        org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "签名密钥不可用"))
                .when(manifestSigner).sign(any());
    }

    @Test
    void decide_approves_andSignsAndAdvancesSession() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        assertThat(result.getSignature()).isNotBlank();
        assertThat(result.getDecidedBy()).isEqualTo("dm-1");
        verify(approvalRepository).save(any());
        verify(sessionService).markApproved(any());
    }

    @Test
    void decide_rejectsWhenPackageNotReady() {
        // 包 status=FAILED
        stubPackageStatus("FAILED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenValidationNotPassed() {
        stubValidationStatus("BLOCKED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenSessionNotReadyForApproval() {
        stubSessionStatus("EDITING");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    /** 哈希链不变量的显式断言:lanelet2Sha256 缺失即拒(蓝图核心不变量第 1 条)。 */
    @Test
    void decide_rejectsWhenHashChainIncomplete() {
        stubPackageLanelet2Sha256(null);

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenRejectedWithoutReason() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.REJECTED);   // 无 reason

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_REASON_REQUIRED));
        verify(approvalRepository, never()).save(any());
    }

    /** 拒绝:不签名、不推进会话(改判路径依赖会话仍在 READY_FOR_APPROVAL)。 */
    @Test
    void decide_rejects_withoutSignatureAndWithoutSessionAdvance() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.REJECTED);
        req.setReason("通道走向不对");
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("REJECTED");
        assertThat(result.getSignature()).isNull();
        assertThat(result.getManifest()).isNull();
        assertThat(result.getReason()).isEqualTo("通道走向不对");
        verify(sessionService, never()).markApproved(any());
        verify(manifestSigner, never()).sign(any());
    }

    /** 幂等:重复提交同一决议返回既有行,不新增、不重新签名。 */
    @Test
    void decide_returnsExistingDecision_whenSameDecisionResubmitted() {
        stubExistingEffectiveDecision("APPROVED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        verify(approvalRepository, never()).save(any());
        verify(manifestSigner, never()).sign(any());
    }

    /** 改判:拒绝后批准,旧行置 superseded,插新行,无需重跑 build。 */
    @Test
    void decide_supersedesOldDecision_whenDecisionChanged() {
        stubApprovableContext();
        stubExistingEffectiveDecision("REJECTED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        assertThat(result.getSignature()).isNotBlank();
        // 旧行被置 superseded 后保存 + 新行保存 = 两次 save
        verify(approvalRepository, org.mockito.Mockito.times(2)).save(any());
    }

    /**
     * 并发审批恢复:save 撞部分唯一索引(DataIntegrityViolationException)时,catch 块
     * 重查生效决议返回,转幂等语义而非报错。防误删 catch 块或改返回逻辑。
     *
     * <p>场景:本请求与另一个并发请求同时审批同一个包——本请求走完门禁与签名后,
     * save 时撞唯一索引(并发赢家先落库)。catch 块重查拿到赢家的 APPROVED 决议返回。
     */
    @Test
    void decide_recoversFromConcurrentInsertAndReturnsExistingDecision() {
        stubApprovableContext();

        // 并发赢家先落库的既有 APPROVED 决议(catch 块重查时返回它)
        var concurrentWinner = new ApprovalEntity();
        concurrentWinner.setId(UUID.randomUUID());
        concurrentWinner.setMapPackageId(packageId);
        concurrentWinner.setDecision("APPROVED");
        concurrentWinner.setDecidedBy("dm-winner");
        concurrentWinner.setDecidedAt(Instant.now());
        concurrentWinner.setSuperseded(false);
        concurrentWinner.setCreatedAt(Instant.now());
        concurrentWinner.setManifestJson("{\"schemaVersion\":\"1.0\"}");
        concurrentWinner.setSignature("c2ln");
        concurrentWinner.setSigningKeyId("test");

        // 链式 stub 覆盖 stubContext 的 lenient empty 桩:
        // 第一次调用(幂等检查,line 102)返回 empty → 不命中幂等,继续走门禁与签名;
        // 第二次调用(catch 块重查,line 151)返回赢家的既有决议。
        when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(concurrentWinner));

        // save 撞唯一索引(与 stubSigningFailure 同 doThrow 语法)
        org.mockito.Mockito.doThrow(
                        new org.springframework.dao.DataIntegrityViolationException("并发唯一索引冲突"))
                .when(approvalRepository).save(any());

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        // 不抛异常:返回并发赢家的既有决议(签名非空,是赢家的签名)
        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        assertThat(result.getSignature()).isNotBlank();
        assertThat(result.getDecidedBy()).isEqualTo("dm-winner");
        // save 被调用过(本请求的插入尝试确实发生了,只是撞了唯一索引)
        verify(approvalRepository).save(any());
        // findByMapPackageIdAndSupersededFalse 被调用两次:幂等检查 + catch 重查
        verify(approvalRepository, org.mockito.Mockito.times(2))
                .findByMapPackageIdAndSupersededFalse(packageId);
    }

    /** 系统故障不落库(沿用 M2-6 裁决 R3):半条"已批准但未签名"的记录比没有更糟。 */
    @Test
    void decide_doesNotPersist_whenSigningFails() {
        stubApprovableContext();
        stubSigningFailure();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.SIGNING_KEY_UNAVAILABLE));
        verify(approvalRepository, never()).save(any());
    }

    /** approvable 必须与 decide 的实际受理结果一致(共用同一判定方法)。 */
    @Test
    void getSummary_approvableMatchesDecideOutcome() {
        stubApprovableContext();

        assertThat(newService().getSummary(packageId).getApprovable()).isTrue();
    }

    @Test
    void getSummary_approvableIsFalse_whenPackageNotReady() {
        stubPackageStatus("FAILED");

        var summary = newService().getSummary(packageId);

        assertThat(summary.getApprovable()).isFalse();
        assertThat(summary.getApprovalBlockedReason()).isNotBlank();
    }
}
