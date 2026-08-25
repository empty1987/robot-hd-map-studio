package com.hdmapstudio.studioapi.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hdmapstudio.studioapi.approval.ApprovalEntity;
import com.hdmapstudio.studioapi.approval.ApprovalRepository;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.DeploymentJob;
import com.hdmapstudio.studioapi.contracts.DeploymentJobStatus;
import com.hdmapstudio.studioapi.contracts.DeploymentResult;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapRevision;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import com.hdmapstudio.studioapi.mappackage.MapPackageEntity;
import com.hdmapstudio.studioapi.mappackage.MapPackageRepository;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * DeploymentService 单元测试(M3-B Task 6)。
 *
 * <p>覆盖四道门禁、建单幂等、trigger 成功/失败、回执成功/失败/幂等、超时兜底。
 * 装配照抄 ApprovalServiceTest:@Mock 字段 + 手动 new 构造 + 共享 stub helper。
 */
@ExtendWith(MockitoExtension.class)
class DeploymentServiceTest {

    @Mock private DeploymentJobRepository deploymentJobRepository;
    @Mock private MapPackageRepository packageRepository;
    @Mock private ApprovalRepository approvalRepository;
    @Mock private RevisionService revisionService;
    @Mock private SessionService sessionService;
    @Mock private ReleaseAgentClient releaseAgentClient;

    private UUID packageId;
    private UUID revisionId;
    private UUID sessionId;
    private UUID jobId;

    @BeforeEach
    void setUp() {
        packageId = UUID.randomUUID();
        revisionId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
        jobId = UUID.randomUUID();
    }

    private DeploymentService newService() {
        return new DeploymentService(
                deploymentJobRepository, packageRepository, approvalRepository,
                revisionService, sessionService, releaseAgentClient);
    }

    /** 造一个 READY 包(哈希链完整),status 可调。 */
    private MapPackageEntity pkg(String status) {
        var p = new MapPackageEntity();
        p.setId(packageId);
        p.setValidationRunId(UUID.randomUUID());
        p.setRevisionId(revisionId);
        p.setStatus(status);
        p.setPointCloudSha256("c".repeat(64));
        p.setLanelet2Sha256("a".repeat(64));
        p.setRuleSetVersion("2026.1");
        p.setCreatedAt(Instant.now());
        return p;
    }

    /** 造一条 approval 生效行;APPROVED 时带 manifestJson/signature/signingKeyId。 */
    private ApprovalEntity approval(String decision) {
        var a = new ApprovalEntity();
        a.setId(UUID.randomUUID());
        a.setMapPackageId(packageId);
        a.setDecision(decision);
        a.setDecidedBy("dm-1");
        a.setDecidedAt(Instant.now());
        a.setSuperseded(false);
        a.setCreatedAt(Instant.now());
        if ("APPROVED".equals(decision)) {
            a.setManifestJson("{\"schemaVersion\":\"1.1\"}");
            a.setSignature("c2ln");
            a.setSigningKeyId("test");
        }
        return a;
    }

    /** 造一个工单实体(从 DB 查回语义,状态/回滚源/结果可调)。 */
    private DeploymentJobEntity job(
            String status, UUID previous, UUID current,
            Instant triggeredAt, Instant completedAt, String result) {
        var j = new DeploymentJobEntity();
        j.setId(jobId);
        j.setMapPackageId(packageId);
        j.setMapSessionId(sessionId);
        j.setStatus(status);
        j.setPreviousStablePackageId(previous);
        j.setCurrentStablePackageId(current);
        j.setResult(result);
        j.setTriggeredAt(triggeredAt);
        j.setCompletedAt(completedAt);
        j.setCreatedAt(Instant.now());
        return j;
    }

    /**
     * 基础装配:一次性设置 package/approval/session/revision/job 五层 stub,不互相覆盖。
     * 仿照 ApprovalServiceTest 的 stubContext 思路:每个 helper 只改自己要测的维度。
     */
    private void stubContext(String pkgStatus, String approvalDecision, String sessionStatus) {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg(pkgStatus)));
        if (approvalDecision != null) {
            lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                    .thenReturn(Optional.of(approval(approvalDecision)));
        } else {
            lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                    .thenReturn(Optional.empty());
        }
        var rev = new MapRevision();
        rev.setId(revisionId);
        rev.setSessionId(sessionId);
        lenient().when(revisionService.getRevisionOrThrow(revisionId)).thenReturn(rev);
        var session = new MapSession();
        session.setId(sessionId);
        session.setStatus(SessionStatus.fromValue(sessionStatus));
        lenient().when(sessionService.getSessionOrThrow(sessionId)).thenReturn(session);
        // 默认无既有工单 + 首次发布(previous=NULL)
        lenient().when(deploymentJobRepository.findByMapPackageId(packageId))
                .thenReturn(Optional.empty());
        lenient().when(deploymentJobRepository
                .findTopDeliveredByMapSessionIdOrderByCompletedAtDesc(sessionId))
                .thenReturn(Optional.empty());
        // save 默认返回传入实体(可追踪状态)
        lenient().when(deploymentJobRepository.save(any()))
                .thenAnswer(i -> i.getArgument(0));
        // createJob trigger 成功分支用 findById 重新加载实体(isNew=false→UPDATE,避免撞主键)。
        // 返回 id=传入值的实体供 setStatus(DEPLOYING)+save(UPDATE),单测 save 桩不区分 INSERT/UPDATE。
        lenient().when(deploymentJobRepository.findById(any(UUID.class)))
                .thenAnswer(i -> {
                    var reloaded = new DeploymentJobEntity();
                    reloaded.setId(i.getArgument(0));
                    return Optional.of(reloaded);
                });
    }

    /** 四道门禁全过 + 首次发布(previous=NULL)。 */
    private void stubApprovableContext() {
        stubContext("READY", "APPROVED", "APPROVED");
    }

    // ==================== createJob ====================

    @Test
    void createJob_rejectsWhenPackageNotReady() {
        stubContext("FAILED", "APPROVED", "APPROVED");

        assertThatThrownBy(() -> newService().createJob(packageId, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.DEPLOYMENT_NOT_ALLOWED));
        verify(deploymentJobRepository, never()).save(any());
        verify(releaseAgentClient, never()).triggerDeploy(any());
    }

    @Test
    void createJob_rejectsWhenNoApprovedDecision() {
        stubContext("READY", null, "APPROVED");

        assertThatThrownBy(() -> newService().createJob(packageId, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.DEPLOYMENT_NOT_ALLOWED));
        verify(deploymentJobRepository, never()).save(any());
        verify(releaseAgentClient, never()).triggerDeploy(any());
    }

    @Test
    void createJob_rejectsWhenSessionNotApproved() {
        stubContext("READY", "APPROVED", "EDITING");

        assertThatThrownBy(() -> newService().createJob(packageId, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.DEPLOYMENT_NOT_ALLOWED));
        verify(deploymentJobRepository, never()).save(any());
        verify(releaseAgentClient, never()).triggerDeploy(any());
    }

    @Test
    void createJob_createsAndTriggersAndAdvancesSession() {
        stubApprovableContext();
        when(releaseAgentClient.triggerDeploy(any())).thenReturn(true);

        DeploymentJob result = newService().createJob(packageId, "dm-1");

        assertThat(result.getStatus()).isEqualTo(DeploymentJobStatus.DEPLOYING);
        assertThat(result.getTriggeredAt()).isNotNull();
        // CREATED INSERT + DEPLOYING UPDATE
        verify(deploymentJobRepository, times(2)).save(any());
        verify(sessionService).markDeploying(sessionId);
        verify(releaseAgentClient).triggerDeploy(any());
    }

    /**
     * 幂等:save 撞唯一索引(DataIntegrityViolationException)→ catch 重查返回既有工单。
     * 仿照 ApprovalServiceTest.decide_recoversFromConcurrentInsertAndReturnsExistingDecision。
     */
    @Test
    void createJob_returnsExistingWhenDuplicateMapPackage() {
        stubApprovableContext();
        // 并发赢家先落库的既有 DEPLOYING 工单
        var existing = job("DEPLOYING", null, null, Instant.now().minusSeconds(5), null, null);
        // 第一次查(查既有,门禁后)→ empty → 走新建;第二次查(catch 重查)→ 既有工单
        when(deploymentJobRepository.findByMapPackageId(packageId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existing));
        // save 撞唯一索引
        org.mockito.Mockito.doThrow(new DataIntegrityViolationException("并发唯一索引冲突"))
                .when(deploymentJobRepository).save(any());

        DeploymentJob result = newService().createJob(packageId, "dm-1");

        // 返回既有工单(不抛异常,转幂等语义)
        assertThat(result.getStatus()).isEqualTo(DeploymentJobStatus.DEPLOYING);
        assertThat(result.getId()).isEqualTo(jobId);
        // catch 直接 return,不 trigger(对方在处理)
        verify(releaseAgentClient, never()).triggerDeploy(any());
        verify(sessionService, never()).markDeploying(any());
    }

    /**
     * trigger 失败(返回 false):工单保持 CREATED,不推进会话。
     * 调用方可重试 createJob(幂等,重查到 CREATED 工单并重试 trigger)。
     */
    @Test
    void createJob_keepsCreatedWhenTriggerFails() {
        stubApprovableContext();
        when(releaseAgentClient.triggerDeploy(any())).thenReturn(false);

        DeploymentJob result = newService().createJob(packageId, "dm-1");

        assertThat(result.getStatus()).isEqualTo(DeploymentJobStatus.CREATED);
        assertThat(result.getTriggeredAt()).isNull();
        // 仅 CREATED INSERT,无 DEPLOYING UPDATE
        verify(deploymentJobRepository, times(1)).save(any());
        verify(sessionService, never()).markDeploying(any());
    }

    // ==================== processReceipt ====================

    @Test
    void processReceipt_successAdvancesToDelivered() {
        UUID prevPkg = UUID.randomUUID();
        var j = job("DEPLOYING", prevPkg, null, Instant.now().minusSeconds(30), null, null);
        when(deploymentJobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(j));

        newService().processReceipt(jobId, DeploymentResult.SUCCESS, "{\"ok\":true}");

        assertThat(j.getStatus()).isEqualTo("DELIVERED");
        assertThat(j.getCurrentStablePackageId()).isEqualTo(packageId);
        assertThat(j.getResult()).isEqualTo("SUCCESS");
        assertThat(j.getReceiptPayload()).isEqualTo("{\"ok\":true}");
        assertThat(j.getCompletedAt()).isNotNull();
        verify(sessionService).markDelivered(sessionId);
        verify(sessionService, never()).markFailed(any());
    }

    @Test
    void processReceipt_failureAdvancesToFailed() {
        // previous 非 NULL → current 回滚到 previous
        UUID prevPkg = UUID.randomUUID();
        var j = job("DEPLOYING", prevPkg, null, Instant.now().minusSeconds(30), null, null);
        when(deploymentJobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(j));

        newService().processReceipt(jobId, DeploymentResult.LOAD_FAILED, "{\"err\":\"load\"}");

        assertThat(j.getStatus()).isEqualTo("FAILED");
        assertThat(j.getCurrentStablePackageId()).isEqualTo(prevPkg);
        assertThat(j.getResult()).isEqualTo("LOAD_FAILED");
        assertThat(j.getReceiptPayload()).isEqualTo("{\"err\":\"load\"}");
        verify(sessionService).markFailed(sessionId);
        verify(sessionService, never()).markDelivered(any());
    }

    /** previous 为 NULL(首次发布失败)→ current 亦 NULL。 */
    @Test
    void processReceipt_failureWithNullPreviousLeavesCurrentNull() {
        var j = job("DEPLOYING", null, null, Instant.now().minusSeconds(30), null, null);
        when(deploymentJobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(j));

        newService().processReceipt(jobId, DeploymentResult.TIMEOUT, "{\"timeout\":true}");

        assertThat(j.getStatus()).isEqualTo("FAILED");
        assertThat(j.getCurrentStablePackageId()).isNull();
        assertThat(j.getResult()).isEqualTo("TIMEOUT");
        verify(sessionService).markFailed(sessionId);
    }

    /** 幂等:工单已终结(DELIVERED/FAILED)→ 静默返回,不写不抛。 */
    @Test
    void processReceipt_idempotentWhenAlreadyFinalized() {
        var j = job("DELIVERED", null, packageId,
                Instant.now().minusSeconds(60), Instant.now(), "SUCCESS");
        when(deploymentJobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(j));

        newService().processReceipt(jobId, DeploymentResult.SUCCESS, "{\"dup\":true}");

        verify(deploymentJobRepository, never()).save(any());
        verify(sessionService, never()).markDelivered(any());
    }

    @Test
    void processReceipt_throwsWhenJobNotFound() {
        when(deploymentJobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> newService()
                .processReceipt(jobId, DeploymentResult.SUCCESS, "{}"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.DEPLOYMENT_JOB_NOT_FOUND));
    }

    // ==================== scanTimeouts ====================

    @Test
    void scanTimeouts_marksStaleDeployingAsFailed() {
        UUID prevPkg = UUID.randomUUID();
        var stale = job("DEPLOYING", prevPkg, null,
                Instant.now().minusSeconds(120), null, null);
        when(deploymentJobRepository.findDeployingJobsOlderThan(any(Instant.class)))
                .thenReturn(List.of(stale));
        // 修复后 scanTimeouts 对每条工单重新 findByIdForUpdate 加锁查询,返回同一实体供 applyFailure 改
        when(deploymentJobRepository.findByIdForUpdate(stale.getId()))
                .thenReturn(Optional.of(stale));

        newService().scanTimeouts();

        assertThat(stale.getStatus()).isEqualTo("FAILED");
        assertThat(stale.getCurrentStablePackageId()).isEqualTo(prevPkg);
        assertThat(stale.getResult()).isEqualTo("TIMEOUT");
        assertThat(stale.getCompletedAt()).isNotNull();
        verify(sessionService).markFailed(sessionId);
    }

    /**
     * 竞态修复覆盖:超时扫描查到 stale(DEPLOYING 快照),但加锁重查时已被 processReceipt
     * 推进到 DELIVERED → 跳过,不覆盖成功终态、不回滚 current、不 markFailed。
     */
    @Test
    void scanTimeouts_skipsJobsAlreadyAdvancedByReceipt() {
        var stale = job("DEPLOYING", null, null,
                Instant.now().minusSeconds(120), null, null);
        when(deploymentJobRepository.findDeployingJobsOlderThan(any(Instant.class)))
                .thenReturn(List.of(stale));
        // 加锁重查时工单已被回执推进到 DELIVERED + current=候选包
        var advanced = job("DELIVERED", null, packageId,
                Instant.now().minusSeconds(120), Instant.now(), "SUCCESS");
        when(deploymentJobRepository.findByIdForUpdate(stale.getId()))
                .thenReturn(Optional.of(advanced));

        newService().scanTimeouts();

        // 不覆盖成功终态
        assertThat(advanced.getStatus()).isEqualTo("DELIVERED");
        assertThat(advanced.getCurrentStablePackageId()).isEqualTo(packageId);
        assertThat(advanced.getResult()).isEqualTo("SUCCESS");
        verify(sessionService, never()).markFailed(any());
        verify(deploymentJobRepository, never()).save(any());
    }

    // ==================== getJob ====================

    @Test
    void getJob_returnsDtoWhenFound() {
        var j = job("DEPLOYING", null, null, Instant.now().minusSeconds(10), null, null);
        when(deploymentJobRepository.findById(jobId)).thenReturn(Optional.of(j));

        DeploymentJob result = newService().getJob(jobId);

        assertThat(result.getId()).isEqualTo(jobId);
        assertThat(result.getStatus()).isEqualTo(DeploymentJobStatus.DEPLOYING);
        assertThat(result.getMapPackageId()).isEqualTo(packageId);
    }

    @Test
    void getJob_throwsWhenNotFound() {
        when(deploymentJobRepository.findById(jobId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> newService().getJob(jobId))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.DEPLOYMENT_JOB_NOT_FOUND));
    }
}
