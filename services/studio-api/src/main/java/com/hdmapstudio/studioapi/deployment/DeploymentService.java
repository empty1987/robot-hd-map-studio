package com.hdmapstudio.studioapi.deployment;

import com.hdmapstudio.studioapi.approval.ApprovalEntity;
import com.hdmapstudio.studioapi.approval.ApprovalRepository;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.DeploymentJob;
import com.hdmapstudio.studioapi.contracts.DeploymentJobStatus;
import com.hdmapstudio.studioapi.contracts.DeploymentResult;
import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import com.hdmapstudio.studioapi.mappackage.MapPackageEntity;
import com.hdmapstudio.studioapi.mappackage.MapPackageRepository;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发布工单状态机主服务(M3-B Task 6)。
 *
 * <p>四道门禁(任一不过即 409 DEPLOYMENT_NOT_ALLOWED,不落库):
 * <ol>
 *   <li>包存在且 status=READY(与 ApprovalService 同语义);</li>
 *   <li>map_approval 有 APPROVED 生效行(带签名,供 release-agent 验签);</li>
 *   <li>会话状态=APPROVED(D-FSM-6 前置);</li>
 *   <li>无既有活跃工单(由 uk_deployment_job_map_package 唯一索引保证)。</li>
 * </ol>
 *
 * <p>状态机:CREATED → DEPLOYING → {DELIVERED | FAILED}。
 * ROLLBACK_REQUESTED 是瞬时中间态,在工单与会话侧均不持久化(直接落 FAILED),见裁决 R2。
 *
 * <p>并发与幂等模式照抄 ApprovalService:
 * <ul>
 *   <li>建单并发:撞唯一索引 → catch DataIntegrityViolationException → 重查返回既有工单;</li>
 *   <li>回执并发:已终结(DELIVERED/FAILED)→ 静默幂等返回(裁决 R1,不抛 DEPLOYMENT_ALREADY_FINALIZED)。</li>
 * </ul>
 */
@Service
public class DeploymentService {

    private static final Logger log = LoggerFactory.getLogger(DeploymentService.class);

    /** 超时兜底阈值(spec 7.3,默认 60s)。DEPLOYING 工单超时未回执 → 判 FAILED。 */
    private static final long DEPLOYMENT_TIMEOUT_SECONDS = 60;

    private final DeploymentJobRepository deploymentJobRepository;
    private final MapPackageRepository packageRepository;
    private final ApprovalRepository approvalRepository;
    private final RevisionService revisionService;
    private final SessionService sessionService;
    private final ReleaseAgentClient releaseAgentClient;

    public DeploymentService(
            DeploymentJobRepository deploymentJobRepository,
            MapPackageRepository packageRepository,
            ApprovalRepository approvalRepository,
            RevisionService revisionService,
            SessionService sessionService,
            ReleaseAgentClient releaseAgentClient) {
        this.deploymentJobRepository = deploymentJobRepository;
        this.packageRepository = packageRepository;
        this.approvalRepository = approvalRepository;
        this.revisionService = revisionService;
        this.sessionService = sessionService;
        this.releaseAgentClient = releaseAgentClient;
    }

    /**
     * 建单 + 触发发布(DEPLOY-1 + DEPLOY-2,同请求顺序执行)。
     *
     * <p>建单是幂等点(唯一约束),触发是状态推进点。trigger 失败时工单保持 CREATED,
     * 不推进会话(裁决 R3)——调用方可重试 createJob(幂等,重查到 CREATED 工单并重试 trigger)。
     *
     * @param mapPackageId 候选包 ID
     * @param actorSubject 操作者主体(审计日志用,当前不持久化到工单行)
     * @return DeploymentJob DTO
     */
    @Transactional
    public DeploymentJob createJob(UUID mapPackageId, String actorSubject) {
        // 门禁 1:包存在且 status=READY
        MapPackageEntity pkg = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "候选包不存在: " + mapPackageId));
        if (!"READY".equals(pkg.getStatus())) {
            throw new ApiException(
                    ErrorCode.DEPLOYMENT_NOT_ALLOWED, HttpStatus.CONFLICT,
                    "候选包未就绪(当前状态: " + pkg.getStatus() + ")");
        }

        // 门禁 2:有 APPROVED 生效行(带签名,供 release-agent 验签)
        ApprovalEntity approval = approvalRepository
                .findByMapPackageIdAndSupersededFalse(mapPackageId)
                .filter(a -> "APPROVED".equals(a.getDecision()))
                .orElseThrow(() -> new ApiException(
                        ErrorCode.DEPLOYMENT_NOT_ALLOWED, HttpStatus.CONFLICT,
                        "无 APPROVED 生效决议,不可发布"));

        // 门禁 3:会话状态=APPROVED(D-FSM-6 前置)
        UUID sessionId = revisionService.getRevisionOrThrow(pkg.getRevisionId()).getSessionId();
        String sessionStatus = sessionService.getSessionOrThrow(sessionId).getStatus().getValue();
        if (!SessionStatus.APPROVED.getValue().equals(sessionStatus)) {
            throw new ApiException(
                    ErrorCode.DEPLOYMENT_NOT_ALLOWED, HttpStatus.CONFLICT,
                    "会话状态不允许发布(当前状态: " + sessionStatus + ")");
        }

        // 固化 previousStablePackageId:最近 DELIVERED 工单的 current_stable_package_id。
        // 首次发布无 DELIVERED 工单 → previous 为 NULL。该值创建后永不改变(spec 3.2 裁决 2)。
        UUID previousStablePackageId = deploymentJobRepository
                .findTopDeliveredByMapSessionIdOrderByCompletedAtDesc(sessionId)
                .map(DeploymentJobEntity::getCurrentStablePackageId)
                .orElse(null);

        // 查既有工单(幂等):同一候选包最多一条工单(uk_deployment_job_map_package)
        Optional<DeploymentJobEntity> existing = deploymentJobRepository.findByMapPackageId(mapPackageId);

        DeploymentJobEntity job;
        if (existing.isPresent()) {
            // 幂等命中:返回既有工单。若 CREATED(之前 trigger 失败)则下方重试 trigger;
            // DEPLOYING/DELIVERED/FAILED 直接返回。
            job = existing.get();
            log.debug("建单幂等命中,返回既有工单 jobId={} status={}", job.getId(), job.getStatus());
        } else {
            // 新建 CREATED 工单
            job = new DeploymentJobEntity();
            job.setId(UUID.randomUUID());
            job.setMapPackageId(mapPackageId);
            job.setMapSessionId(sessionId);
            job.setStatus("CREATED");
            job.setPreviousStablePackageId(previousStablePackageId);
            job.setCreatedAt(Instant.now());
            try {
                job = deploymentJobRepository.save(job);
                log.info("建单成功 jobId={} mapPackageId={} actor={}", job.getId(), mapPackageId, actorSubject);
            } catch (DataIntegrityViolationException e) {
                // 并发撞唯一索引:对方先落库,重查返回既有工单(转幂等语义而非报错)。
                // 对方已在处理,本请求退让,不 trigger。
                log.warn("并发建单冲突,返回既有工单 mapPackageId={}", mapPackageId);
                return deploymentJobRepository.findByMapPackageId(mapPackageId)
                        .map(this::toApiModel)
                        .orElseThrow(() -> e);
            }
        }

        // 触发 release-agent(仅 CREATED 状态)。既有工单若为 CREATED(trigger 之前失败)也重试。
        if ("CREATED".equals(job.getStatus())) {
            var req = new DeploymentTriggerRequest(
                    job.getId(), mapPackageId, pkg.getOsmObjectKey(),
                    approval.getManifestJson(), approval.getSignature(), approval.getSigningKeyId());
            req.setPreviousStablePackageId(job.getPreviousStablePackageId());

            if (releaseAgentClient.triggerDeploy(req)) {
                // DEPLOY-2:工单 CREATED→DEPLOYING + 会话 APPROVED→DEPLOYING(D-FSM-5,同事务)
                // 重新从库加载实体再更新:job 若是新建的(no-arg 构造器,isNew=true),
                // 直接 save 会再走 INSERT 撞主键(DeploymentJobEntity.isNew 是 final 不可变)。
                // findById 返回的实体经 @PersistenceCreator 构造,isNew=false → save 走 UPDATE。
                // 对齐 ApprovalEntity 的"查改存"模式(ApprovalService 改判时也先查再改)。
                DeploymentJobEntity persisted = deploymentJobRepository.findById(job.getId())
                        .orElseThrow();
                persisted.setStatus("DEPLOYING");
                persisted.setTriggeredAt(Instant.now());
                deploymentJobRepository.save(persisted);
                job = persisted;
                sessionService.markDeploying(sessionId);
                log.info("触发发布成功,工单进入 DEPLOYING jobId={}", job.getId());
            }
            // 裁决 R3:trigger 失败(false)→ 工单保持 CREATED,不 markDeploying。
            // 调用方可重试 createJob(幂等,重查到 CREATED 工单并重试 trigger)。
        }

        return toApiModel(job);
    }

    /**
     * 查工单状态。不存在抛 404 DEPLOYMENT_JOB_NOT_FOUND。
     */
    @Transactional(readOnly = true)
    public DeploymentJob getJob(UUID jobId) {
        return toApiModel(findJobOrThrow(jobId));
    }

    /**
     * 处理回执(DEPLOY-3 成功 / DEPLOY-4 失败)。
     *
     * <p>幂等(裁决 R1):工单已终结(DELIVERED/FAILED)→ 静默返回,不抛 DEPLOYMENT_ALREADY_FINALIZED。
     * 回执可能重复(release-agent 重传或超时后迟到),幂等返回避免重复处理。
     *
     * <p>ROLLBACK_REQUESTED 是瞬时中间态,工单直接 DEPLOYING→FAILED(裁决 R2,不持久化中间态)。
     *
     * @param jobId      工单 ID
     * @param result     SUCCESS / LOAD_FAILED / TIMEOUT
     * @param payloadJson 回执原文(落 receipt_payload,审计用)
     */
    @Transactional
    public void processReceipt(UUID jobId, DeploymentResult result, String payloadJson) {
        // FOR UPDATE 锁行:回执可能并发到达(release-agent 重传 + 超时扫描),
        // 串行化处理避免成功/失败回执竞态导致终态不一致(对齐 MapSessionRepository.findByIdForUpdate)。
        DeploymentJobEntity job = deploymentJobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.DEPLOYMENT_JOB_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "发布工单不存在: " + jobId));

        // 幂等:已终结 → 静默返回
        String status = job.getStatus();
        if ("DELIVERED".equals(status) || "FAILED".equals(status)) {
            log.debug("回执幂等命中,工单已终结 jobId={} status={}", jobId, status);
            return;
        }

        if (result == DeploymentResult.SUCCESS) {
            // DEPLOY-3:工单 DELIVERED + current=候选包 + 会话 DELIVERED
            job.setStatus("DELIVERED");
            job.setCurrentStablePackageId(job.getMapPackageId());
            job.setResult(result.getValue());
            job.setReceiptPayload(payloadJson);
            job.setCompletedAt(Instant.now());
            deploymentJobRepository.save(job);
            sessionService.markDelivered(job.getMapSessionId());
            log.info("发布成功,工单 DELIVERED jobId={}", jobId);
        } else {
            // DEPLOY-4:LOAD_FAILED/TIMEOUT → 工单 FAILED + current 回滚到 previous + 会话 FAILED
            applyFailure(job, result.getValue(), payloadJson);
        }
    }

    /**
     * 超时兜底扫描(spec 7.3)。
     *
     * <p>查 DEPLOYING 且 triggered_at 早于阈值(now - 60s)的工单,逐条判 FAILED(TIMEOUT)。
     * 不反查 release-agent(它可能崩溃),倾向安全回滚。
     * release-agent 事后若回传成功回执 → 工单已 FAILED,processReceipt 幂等跳过。
     */
    @Transactional
    public void scanTimeouts() {
        Instant threshold = Instant.now().minusSeconds(DEPLOYMENT_TIMEOUT_SECONDS);
        List<DeploymentJobEntity> stale = deploymentJobRepository.findDeployingJobsOlderThan(threshold);
        for (DeploymentJobEntity s : stale) {
            // 重新加锁查询:超时扫描可能与迟到的成功回执并发(findDeployingJobsOlderThan 是无锁快照 SELECT)。
            // FOR UPDATE 锁行后读到最新状态;若已被 processReceipt 推进到 DELIVERED/FAILED,幂等跳过,
            // 避免把成功发布覆盖为 FAILED + 错误回滚 current(lost-update,破坏哈希链)。
            DeploymentJobEntity job = deploymentJobRepository.findByIdForUpdate(s.getId()).orElse(null);
            if (job == null) {
                continue;
            }
            String status = job.getStatus();
            if (!"DEPLOYING".equals(status)) {
                log.debug("超时扫描命中但工单已被回执推进,跳过 jobId={} status={}", job.getId(), status);
                continue;
            }
            log.warn("发布工单超时,判 FAILED jobId={} triggeredAt={}",
                    job.getId(), job.getTriggeredAt());
            applyFailure(job, "TIMEOUT", "{\"reason\":\"deployment_timeout\"}");
        }
    }

    /**
     * 失败处理公共逻辑(processReceipt 失败分支与 scanTimeouts 共用,DRY)。
     *
     * <p>工单 DEPLOYING→FAILED(直接跳过 ROLLBACK_REQUESTED 中间态,裁决 R2),
     * current 指回 previous(首次发布 previous 为 NULL 则 current 亦 NULL),
     * 会话 markFailed(只在 DEPLOYING 时推进,幂等)。
     */
    private void applyFailure(DeploymentJobEntity job, String resultValue, String payloadJson) {
        job.setStatus("FAILED");
        // current 回滚到 previous(spec 3.2 裁决 3;previous NULL 则 current NULL)
        job.setCurrentStablePackageId(job.getPreviousStablePackageId());
        job.setResult(resultValue);
        job.setReceiptPayload(payloadJson);
        job.setCompletedAt(Instant.now());
        deploymentJobRepository.save(job);
        sessionService.markFailed(job.getMapSessionId());
        log.info("发布失败,工单 FAILED jobId={} result={} current={}",
                job.getId(), resultValue, job.getCurrentStablePackageId());
    }

    /** 查工单,不存在抛 404 DEPLOYMENT_JOB_NOT_FOUND。 */
    private DeploymentJobEntity findJobOrThrow(UUID jobId) {
        return deploymentJobRepository.findById(jobId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.DEPLOYMENT_JOB_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "发布工单不存在: " + jobId));
    }

    /**
     * 实体 → 契约 DeploymentJob DTO。
     * Instant→OffsetDateTime(UTC),status/result String→枚举(可空)。
     */
    private DeploymentJob toApiModel(DeploymentJobEntity e) {
        var d = new DeploymentJob();
        d.setId(e.getId());
        d.setMapPackageId(e.getMapPackageId());
        d.setMapSessionId(e.getMapSessionId());
        d.setStatus(DeploymentJobStatus.fromValue(e.getStatus()));
        d.setPreviousStablePackageId(e.getPreviousStablePackageId());
        d.setCurrentStablePackageId(e.getCurrentStablePackageId());
        if (e.getResult() != null) {
            d.setResult(DeploymentResult.fromValue(e.getResult()));
        }
        if (e.getTriggeredAt() != null) {
            d.setTriggeredAt(e.getTriggeredAt().atOffset(ZoneOffset.UTC));
        }
        if (e.getCompletedAt() != null) {
            d.setCompletedAt(e.getCompletedAt().atOffset(ZoneOffset.UTC));
        }
        if (e.getCreatedAt() != null) {
            d.setCreatedAt(e.getCreatedAt().atOffset(ZoneOffset.UTC));
        }
        return d;
    }
}
