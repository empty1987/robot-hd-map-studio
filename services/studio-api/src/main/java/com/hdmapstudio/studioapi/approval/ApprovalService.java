package com.hdmapstudio.studioapi.approval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ApprovalDecision;
import com.hdmapstudio.studioapi.contracts.ApprovalRequest;
import com.hdmapstudio.studioapi.contracts.ApprovalSummary;
import com.hdmapstudio.studioapi.contracts.CoordinateReference;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackageManifest;
import com.hdmapstudio.studioapi.contracts.PackageHashChain;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import com.hdmapstudio.studioapi.contracts.ValidationSummary;
import com.hdmapstudio.studioapi.mappackage.MapPackageEntity;
import com.hdmapstudio.studioapi.mappackage.MapPackageRepository;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ApprovalModule 业务服务(M3-A)。
 *
 * <p>四道门禁(任一不过即 409 APPROVAL_NOT_ALLOWED,不落库):
 * 1. 包存在且 status=READY
 * 2. 关联 ValidationRun.status=PASSED
 * 3. 会话状态=READY_FOR_APPROVAL
 * 4. 哈希链完整(pointCloudSha256 与 lanelet2Sha256 均非空)
 *
 * <p>门禁 4 表面冗余(READY 包必有二者),但它是哈希链不变量的显式断言
 * ——蓝图核心不变量第 1 条:任何一环缺失都应视为错误。签名前最后一刻再验一次。
 *
 * <p>signAndPersist 的顺序:门禁 → 组装 manifest → 签名 → 落库 + 推进会话。
 * 签名失败不落任何库(沿用 M2-6 裁决 R3)——半条"已批准但未签名"的记录会让
 * M3-B 拿到无法验签的授权。
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private static final String DECISION_APPROVED = "APPROVED";
    private static final String DECISION_REJECTED = "REJECTED";
    // M3-B:引入 autowareCompatibility 字段,manifest schema 升至 1.1
    private static final String MANIFEST_SCHEMA_VERSION = "1.1";

    private final ApprovalRepository approvalRepository;
    private final MapPackageRepository packageRepository;
    private final ValidationRunRepository validationRunRepository;
    private final RevisionService revisionService;
    private final SessionService sessionService;
    private final ManifestSigner manifestSigner;
    private final ObjectMapper objectMapper;

    public ApprovalService(
            ApprovalRepository approvalRepository,
            MapPackageRepository packageRepository,
            ValidationRunRepository validationRunRepository,
            RevisionService revisionService,
            SessionService sessionService,
            ManifestSigner manifestSigner,
            ObjectMapper objectMapper) {
        this.approvalRepository = approvalRepository;
        this.packageRepository = packageRepository;
        this.validationRunRepository = validationRunRepository;
        this.revisionService = revisionService;
        this.sessionService = sessionService;
        this.manifestSigner = manifestSigner;
        this.objectMapper = objectMapper;
    }

    /** 门禁判定结果。decide 与 getSummary 共用,保证 approvable 与实际受理结果一致。 */
    private record GateResult(boolean approvable, String blockedReason) {
        static GateResult ok() { return new GateResult(true, null); }
        static GateResult blocked(String reason) { return new GateResult(false, reason); }
    }

    @Transactional
    public ApprovalDecision decide(UUID mapPackageId, ApprovalRequest request, String decidedBy) {
        String decision = request.getDecision().getValue();

        // 1. 请求校验先于门禁:REJECTED 必须给理由(400,与门禁的 409 区分)
        if (DECISION_REJECTED.equals(decision)
                && (request.getReason() == null || request.getReason().isBlank())) {
            throw new ApiException(
                    ErrorCode.APPROVAL_REASON_REQUIRED, HttpStatus.BAD_REQUEST,
                    "拒绝审批必须填写理由");
        }

        // 2. 幂等:生效决议与本次提交相同 → 直接返回,不 save、不重新签名、不查包状态。
        //    幂等命中时包状态已无意义——既有决议本身即证明包曾经存在,返回既有行即可。
        var existing = approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId);
        if (existing.isPresent() && existing.get().getDecision().equals(decision)) {
            return toApiModel(existing.get());
        }

        MapPackageEntity pkg = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND, "候选包不存在"));

        // 3. 四道门禁(REJECTED 同样要过门禁:拒绝一个非法状态的包没有意义)
        GateResult gate = evaluateGate(pkg);
        if (!gate.approvable()) {
            throw new ApiException(
                    ErrorCode.APPROVAL_NOT_ALLOWED, HttpStatus.CONFLICT, gate.blockedReason());
        }

        UUID sessionId = revisionService.getRevisionOrThrow(pkg.getRevisionId()).getSessionId();
        Instant decidedAt = Instant.now();   // 服务端时间,不取客户端传值

        var entity = new ApprovalEntity();
        entity.setId(UUID.randomUUID());
        entity.setMapPackageId(mapPackageId);
        entity.setDecision(decision);
        entity.setDecidedBy(decidedBy);
        entity.setDecidedAt(decidedAt);
        entity.setSuperseded(false);
        entity.setCreatedAt(Instant.now());

        if (DECISION_APPROVED.equals(decision)) {
            // 4. 签名在落库之前:失败则不落任何库(裁决 R3)
            var signed = manifestSigner.sign(buildManifest(pkg, sessionId, decidedBy, decidedAt));
            entity.setManifestJson(signed.manifestJson());
            entity.setSignature(signed.signature());
            entity.setSigningKeyId(signed.keyId());
        } else {
            entity.setReason(request.getReason());
        }

        try {
            // 5. 改判:必须用 Repository 查出的实体(isNew=false)才会 UPDATE;
            //    新建实体 isNew=true 会变成 INSERT,撞唯一索引
            existing.ifPresent(old -> {
                old.setSuperseded(true);
                approvalRepository.save(old);
            });
            approvalRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            // 7. 并发撞部分唯一索引 → 重查生效决议返回,转幂等语义而非报错
            log.warn("并发审批冲突,返回当前生效决议 mapPackageId={}", mapPackageId);
            return approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId)
                    .map(this::toApiModel)
                    .orElseThrow(() -> e);
        }

        // 6. 只有批准才推进会话;拒绝留在 READY_FOR_APPROVAL 以支持改判(D-FSM-3)
        if (DECISION_APPROVED.equals(decision)) {
            sessionService.markApproved(sessionId);
        }
        return toApiModel(entity);
    }

    /**
     * 四道门禁。decide 与 getSummary 共用,保证 approvable 与实际受理结果永不背离。
     */
    private GateResult evaluateGate(MapPackageEntity pkg) {
        if (!"READY".equals(pkg.getStatus())) {
            return GateResult.blocked("候选包未构建成功(当前状态: " + pkg.getStatus() + ")");
        }
        var run = validationRunRepository.findById(pkg.getValidationRunId()).orElse(null);
        if (run == null || !"PASSED".equals(run.getStatus())) {
            return GateResult.blocked("关联校验运行未通过");
        }
        UUID sessionId = revisionService.getRevisionOrThrow(pkg.getRevisionId()).getSessionId();
        String sessionStatus = sessionService.getSessionOrThrow(sessionId).getStatus().getValue();
        if (!SessionStatus.READY_FOR_APPROVAL.getValue().equals(sessionStatus)) {
            return GateResult.blocked("会话状态不允许审批(当前状态: " + sessionStatus + ")");
        }
        // 哈希链不变量的显式断言(蓝图核心不变量第 1 条),签名前最后一道
        if (pkg.getPointCloudSha256() == null || pkg.getPointCloudSha256().isBlank()
                || pkg.getLanelet2Sha256() == null || pkg.getLanelet2Sha256().isBlank()) {
            return GateResult.blocked("候选包哈希链不完整");
        }
        return GateResult.ok();
    }

    /** 组装被签名的发布授权清单。字段来源见 spec 6.2 节数据来源表。 */
    private MapPackageManifest buildManifest(
            MapPackageEntity pkg, UUID sessionId, String decidedBy, Instant decidedAt) {
        var ctx = sessionService.getProjectContext(sessionId);

        var coord = new CoordinateReference();
        coord.setSrid(ctx.srid());
        // CoordinateReference.origin 是 List<Double>,从 SessionProjectContext 的 double 直接装箱
        coord.setOrigin(List.of(ctx.originX(), ctx.originY(), ctx.originZ()));

        var m = new MapPackageManifest();
        m.setSchemaVersion(MANIFEST_SCHEMA_VERSION);
        m.setMapPackageId(pkg.getId());
        m.setProjectId(ctx.projectId());
        m.setRevisionId(pkg.getRevisionId());
        // 哈希链:一律从 map_package 行读,绝不从快照 JSON 自报值读
        m.setPointCloudSha256(pkg.getPointCloudSha256());
        m.setLanelet2Sha256(pkg.getLanelet2Sha256());
        m.setCoordinateReference(coord);
        m.setRobotModel(ctx.robotModel());
        // M3-B:autowareCompatibility 占位值(M3-B 无真实 Autoware 版本检测)。
        // 在签名范围内,release-agent 验签后据此校验目标兼容性。spec 3.3 schemaVersion 1.1。
        m.setAutowareCompatibility("autoware.universe 1.0-mvp");
        m.setValidationRunId(pkg.getValidationRunId());
        // spec 6.2 数据来源表:validationRuleSetVersion 来自 map_package.rule_set_version,
        // 不从 validation_run 行读取(两值同源 RULE_SET_VERSION 常量,但数据源应对齐 spec)
        m.setValidationRuleSetVersion(pkg.getRuleSetVersion());
        m.setDecidedBy(decidedBy);
        m.setDecidedAt(decidedAt.atOffset(ZoneOffset.UTC));
        return m;
    }

    /** APP 审批决策面板数据:聚合计数 + 哈希链 + 门禁结论,不含逐条 issue。 */
    public ApprovalSummary getSummary(UUID mapPackageId) {
        MapPackageEntity pkg = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND, "候选包不存在"));
        var run = validationRunRepository.findById(pkg.getValidationRunId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "候选包指向的校验运行不存在"));
        ValidationSummary vs = readSummary(run.getSummary());

        var chain = new PackageHashChain();
        chain.setRevisionId(pkg.getRevisionId());
        chain.setValidationRunId(pkg.getValidationRunId());
        chain.setPointCloudSha256(pkg.getPointCloudSha256());
        chain.setLanelet2Sha256(pkg.getLanelet2Sha256());

        GateResult gate = evaluateGate(pkg);

        var summary = new ApprovalSummary();
        summary.setMapPackageId(pkg.getId());
        summary.setPackageStatus(ApprovalSummary.PackageStatusEnum.fromValue(pkg.getStatus()));
        summary.setValidationStatus(ApprovalSummary.ValidationStatusEnum.fromValue(run.getStatus()));
        summary.setRuleSetVersion(pkg.getRuleSetVersion());
        summary.setBlockingCount(vs.getBlockingCount());
        summary.setWarningCount(vs.getWarningCount());
        summary.setByLayer(vs.getByLayer());
        summary.setHashChain(chain);
        summary.setApprovable(gate.approvable());
        summary.setApprovalBlockedReason(gate.blockedReason());
        approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId)
                .ifPresent(a -> summary.setCurrentDecision(toApiModel(a)));
        return summary;
    }

    /**
     * summary TEXT 列 → 契约 ValidationSummary。
     *
     * <p>ValidationService 有同名私有方法,此处独立实现一份(裁决 R2:审批模块不
     * 依赖 ValidationService 的内部方法),与 M2-6 PackageService 的做法一致。
     */
    private ValidationSummary readSummary(String json) {
        if (json == null) {
            var empty = new ValidationSummary();
            empty.setBlockingCount(0);
            empty.setWarningCount(0);
            empty.setByLayer(Map.of());
            return empty;
        }
        try {
            return objectMapper.readValue(json, ValidationSummary.class);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "校验摘要反序列化失败");
        }
    }

    /** 实体 → 契约 ApprovalDecision。manifest 从 manifestJson 反序列化回结构化对象。 */
    private ApprovalDecision toApiModel(ApprovalEntity e) {
        var d = new ApprovalDecision();
        d.setId(e.getId());
        d.setMapPackageId(e.getMapPackageId());
        d.setDecision(ApprovalDecision.DecisionEnum.fromValue(e.getDecision()));
        d.setDecidedBy(e.getDecidedBy());
        d.setDecidedAt(e.getDecidedAt().atOffset(ZoneOffset.UTC));
        d.setReason(e.getReason());
        d.setSignature(e.getSignature());
        d.setSigningKeyId(e.getSigningKeyId());
        if (e.getManifestJson() != null) {
            try {
                d.setManifest(objectMapper.readValue(e.getManifestJson(), MapPackageManifest.class));
            } catch (JsonProcessingException ex) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                        "授权清单反序列化失败");
            }
        }
        return d;
    }
}
