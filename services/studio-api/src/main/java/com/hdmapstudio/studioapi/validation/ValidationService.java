package com.hdmapstudio.studioapi.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.ValidationIssue;
import com.hdmapstudio.studioapi.contracts.ValidationIssueAnchor;
import com.hdmapstudio.studioapi.contracts.ValidationRun;
import com.hdmapstudio.studioapi.contracts.ValidationSummary;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.feature.FeatureService;
import com.hdmapstudio.studioapi.revision.MapRevisionEntity;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ValidationModule 业务服务(M2-1 骨架)。
 *
 * <p>本片只实现"冻结快照 + 创建 ValidationRun"这条链路,**不跑任何校验规则、
 * 不调用 map-worker**——创建出来的 run 停在 RUNNING,由 M2-2 接上 Worker 调用
 * 并回写终态。
 *
 * <p>{@link #startValidation} 是 {@code @Transactional} 的:读取草稿对象、序列化、
 * 写快照、建 run 必须在同一个事务里完成。若中途失败,不能留下"有快照没有 run"或
 * "run 指向不存在快照"的中间状态。
 *
 * <p>本服务不做任何几何计算——那是 map-worker 的职责(见设计规格"架构"节)。
 */
@Service
public class ValidationService {

    private static final Logger log = LoggerFactory.getLogger(ValidationService.class);

    /** 规则集版本。规则变更时递增,写进 ValidationRun 与包清单,保证结论可追溯。 */
    public static final String RULE_SET_VERSION = "2026.1";

    private static final String STATUS_RUNNING = "RUNNING";
    private static final String STATUS_PASSED = "PASSED";
    private static final String STATUS_BLOCKED = "BLOCKED";
    private static final String STATUS_FAILED = "FAILED";

    private final SessionService sessionService;
    private final RevisionService revisionService;
    private final FeatureService featureService;
    private final AssetService assetService;
    private final SnapshotSerializer snapshotSerializer;
    private final RevisionSnapshotRepository snapshotRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationIssueRepository issueRepository;
    private final ObjectMapper objectMapper;
    // M2-2 新增:同步调 map-worker、读 manifest 包围盒、编程式 TX2
    private final MapWorkerClient mapWorkerClient;
    private final ManifestService manifestService;
    private final TransactionTemplate txTemplate;

    public ValidationService(
            SessionService sessionService,
            RevisionService revisionService,
            FeatureService featureService,
            AssetService assetService,
            SnapshotSerializer snapshotSerializer,
            RevisionSnapshotRepository snapshotRepository,
            ValidationRunRepository runRepository,
            ValidationIssueRepository issueRepository,
            ObjectMapper objectMapper,
            MapWorkerClient mapWorkerClient,
            ManifestService manifestService,
            PlatformTransactionManager txManager) {
        this.sessionService = sessionService;
        this.revisionService = revisionService;
        this.featureService = featureService;
        this.assetService = assetService;
        this.snapshotSerializer = snapshotSerializer;
        this.snapshotRepository = snapshotRepository;
        this.runRepository = runRepository;
        this.issueRepository = issueRepository;
        this.objectMapper = objectMapper;
        this.mapWorkerClient = mapWorkerClient;
        this.manifestService = manifestService;
        // 约束 8:runToCompletion 非事务,用编程式 TransactionTemplate 开 TX2 原子写终态。
        // 不用 @Transactional 自调用(同 bean 内 this.finalize(...) 不走代理,TX 不生效)。
        this.txTemplate = new TransactionTemplate(txManager);
    }

    /**
     * 冻结当前草稿快照并创建校验运行。
     *
     * <p>用户在校验期间继续编辑草稿不会影响本次运行的结论——Worker 读的是冻结内容。
     */
    @Transactional
    public ValidationRun startValidation(UUID sessionId) {
        MapSession session = sessionService.getSessionOrThrow(sessionId);
        // 返回的是实体(Step 3a 新增的方法),取 getId() 得到 revisionId
        MapRevisionEntity revision = revisionService.getRevisionEntityBySessionOrThrow(sessionId);

        UUID assetId = session.getPointCloudAssetId();
        if (assetId == null) {
            throw new ApiException(
                    ErrorCode.ASSET_INCOMPLETE,
                    HttpStatus.CONFLICT,
                    "会话尚未绑定点云资产,无法冻结快照");
        }
        PointCloudAsset asset = assetService.getAssetOrThrow(assetId);

        // origin 是 {srid,x,y,z} 四标量(已核实契约),不是坐标数组
        var origin = asset.getOrigin();
        var context = new SnapshotSerializer.SnapshotContext(
                revision.getId(),
                assetId,
                asset.getSha256(),
                asset.getSrid(),
                origin == null ? null : origin.getX(),
                origin == null ? null : origin.getY(),
                origin == null ? null : origin.getZ());

        String canonicalJson = snapshotSerializer.serialize(
                featureService.listFeatures(revision.getId()),
                featureService.listRelations(revision.getId()),
                context);
        String snapshotHash = snapshotSerializer.sha256(canonicalJson);

        RevisionSnapshotEntity snapshot = new RevisionSnapshotEntity();
        snapshot.setId(UUID.randomUUID());
        snapshot.setRevisionId(revision.getId());
        snapshot.setSnapshotHash(snapshotHash);
        snapshot.setContent(canonicalJson);
        snapshot.setCreatedAt(Instant.now());
        snapshotRepository.save(snapshot);

        ValidationRunEntity run = new ValidationRunEntity();
        run.setId(UUID.randomUUID());
        run.setRevisionId(revision.getId());
        run.setSnapshotId(snapshot.getId());
        run.setRuleSetVersion(RULE_SET_VERSION);
        run.setStatus(STATUS_RUNNING);
        run.setStartedAt(Instant.now());
        runRepository.save(run);

        // 会话状态推进:EDITING → VALIDATING(幂等,非 EDITING 时静默跳过)
        sessionService.markValidating(sessionId);

        return toApiModel(run, snapshotHash);
    }

    /**
     * 推进校验运行到终态(约束 8:在 startValidation 的 TX1 提交后执行,自身非事务)。
     *
     * <p>取快照内容 + 资产 manifest 包围盒 → 调 map-worker → TX2 原子写终态。
     * 任何异常(worker 超时/manifest 读取失败)→ FAILED(约束 6)。
     */
    public ValidationRun runToCompletion(UUID runId) {
        try {
            return doRunToCompletion(runId);
        } catch (Exception e) {
            // M2-2 遗留 M3:TX2 自身失败(runToCompletion 内部 finalize 抛)兜底
            // 同步链路下 run 几乎不卡 RUNNING(单次 HTTP 返回终态),此 catch 是最后防线
            // TODO(M2+): 若引入异步校验则补 RUNNING 超时清理(@Scheduled 扫描超时 RUNNING)
            log.error("校验运行异常 runId={}", runId, e);
            throw e;  // 让 Controller 的全局异常处理器映射为 500,不静默吞
        }
    }

    private ValidationRun doRunToCompletion(UUID runId) {
        MapWorkerRequest request;
        try {
            request = buildWorkerRequest(runId); // 取快照 + manifest 包围盒,可能抛
        } catch (Exception e) {
            // 上下文加载失败(manifest 未就绪/不可读)→ FAILED
            return finalizeAsFailed(runId, "上下文加载失败: " + e.getMessage());
        }

        MapWorkerResponse resp;
        try {
            resp = mapWorkerClient.validate(request); // 同步 HTTP,traceId 透传
        } catch (MapWorkerCallException e) {
            // worker 4xx/5xx/超时 → FAILED(约束 6)
            return finalizeAsFailed(runId, "map-worker 调用失败: " + e.getMessage());
        } catch (Exception e) {
            // worker 返回 2xx 但响应体反序列化失败(RestClientException)等未预见异常
            // 若不捕获会逃逸,run 永久卡 RUNNING —— 约束 6 要求一律 FAILED
            return finalizeAsFailed(runId, "map-worker 响应处理失败: " + e.getMessage());
        }

        // worker 正常返回:有 BLOCKING → BLOCKED,否则 PASSED
        String status = resp.hasBlocking() ? STATUS_BLOCKED : STATUS_PASSED;
        return finalizeValidationRun(runId, status, resp);
    }

    /** 组装 worker 请求:快照 content(自洽,含 source 段)+ 资产 manifest 包围盒。 */
    private MapWorkerRequest buildWorkerRequest(UUID runId) throws Exception {
        ValidationRunEntity run = runRepository.findById(runId).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "校验运行不存在"));
        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));

        // 快照自洽(约束 7):source 段含 assetId/sha256/srid/origin,直接解析
        var root = objectMapper.readTree(snapshot.getContent());
        var source = root.get("source");
        UUID assetId = UUID.fromString(source.get("pointCloudAssetId").asText());

        // 包围盒在 manifest(MinIO),不在资产表;manifestUri 在资产上
        var asset = assetService.getAssetOrThrow(assetId);
        if (asset.getManifestUri() == null) {
            throw new IllegalStateException("manifest 尚未生成,无法取包围盒");
        }
        var manifest = manifestService.readManifest(asset.getManifestUri());
        var bbox = manifest.getBoundingBox(); // [minX,minY,minZ,maxX,maxY,maxZ]
        if (bbox == null || bbox.size() < 6) {
            throw new IllegalStateException("manifest 缺少 boundingBox");
        }
        var origin = source.get("origin");
        var meta = new MapWorkerRequest.PointCloudMeta(
                source.get("srid").asInt(),
                new MapWorkerRequest.Origin(
                        origin.get("x").asDouble(), origin.get("y").asDouble(), origin.get("z").asDouble()),
                source.get("pointCloudSha256").asText(),
                new MapWorkerRequest.BoundingBox(
                        bbox.get(0).doubleValue(), bbox.get(1).doubleValue(), bbox.get(2).doubleValue(),
                        bbox.get(3).doubleValue(), bbox.get(4).doubleValue(), bbox.get(5).doubleValue()));
        return new MapWorkerRequest(snapshot.getId(), snapshot.getContent(), meta);
    }

    /** TX2:写正常终态(PASSED/BLOCKED)+ issues + summary,原子。 */
    private ValidationRun finalizeValidationRun(UUID runId, String status, MapWorkerResponse resp) {
        return txTemplate.execute(tx -> {
            ValidationRunEntity run = runRepository.findById(runId).orElseThrow();
            run.setStatus(status);
            run.setFinishedAt(Instant.now());
            run.setSummary(writeSummary(resp.summary(), resp.hasBlocking()));
            runRepository.save(run);

            // 落 issues(软删除/审计靠 issues 表;此处批量插入)
            var entities = resp.issues() == null ? java.util.List.<MapWorkerResponse.Issue>of()
                    : resp.issues();
            issueRepository.saveAll(entities.stream().map(i -> toEntity(runId, i)).toList());
            // 有阻塞项 → 会话退回 EDITING 供修复;PASSED 不在此推进
            // (READY_FOR_APPROVAL 由 PackageService 在包构建成功后推进,见蓝图 8.1)
            if (STATUS_BLOCKED.equals(status)) {
                UUID sessionId = revisionService
                        .getRevisionOrThrow(run.getRevisionId())
                        .getSessionId();
                sessionService.markValidationBlocked(sessionId);
            }
            return getValidationRunOrThrow(runId); // 返回最新 run(含 summary/issues 可后续查)
        });
    }

    /** TX2:写 FAILED(系统故障)+ 零 summary,原子。issues 不落(FAILED 无业务结论)。 */
    private ValidationRun finalizeAsFailed(UUID runId, String reason) {
        // reason 只记日志,不进 summary(契约 ValidationSummary 无 message 字段)
        // 约束 6:FAILED = 系统故障,用户重试;status=FAILED 即足够信号
        log.warn("校验运行失败 runId={} reason={}", runId, reason);
        return txTemplate.execute(tx -> {
            ValidationRunEntity run = runRepository.findById(runId).orElseThrow();
            run.setStatus(STATUS_FAILED);
            run.setFinishedAt(Instant.now());
            run.setSummary(emptySummary());
            runRepository.save(run);
            return getValidationRunOrThrow(runId);
        });
    }

    private ValidationIssueEntity toEntity(UUID runId, MapWorkerResponse.Issue i) {
        ValidationIssueEntity e = new ValidationIssueEntity();
        e.setId(UUID.randomUUID());
        e.setValidationRunId(runId);
        e.setCode(i.code());
        e.setSeverity(i.severity());
        e.setMessage(i.message());
        e.setFeatureId(i.featureId());
        var a = i.anchor();
        e.setAnchorX(a.x());
        e.setAnchorY(a.y());
        e.setAnchorZ(a.z());
        return e;
    }

    /** summary JSON 必须可被 readSummary 反序列化回契约 ValidationSummary(camelCase 字段)。 */
    private String writeSummary(MapWorkerResponse.Summary s, boolean hasBlocking) {
        try {
            var summary = new ValidationSummary();
            summary.setBlockingCount(s != null ? s.blockingCount() : 0);
            summary.setWarningCount(s != null ? s.warningCount() : 0);
            summary.setByLayer(s != null ? s.byLayer() : java.util.Map.of());
            return objectMapper.writeValueAsString(summary);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "摘要序列化失败");
        }
    }

    private String emptySummary() {
        try {
            var summary = new ValidationSummary();
            summary.setBlockingCount(0);
            summary.setWarningCount(0);
            summary.setByLayer(java.util.Map.of());
            return objectMapper.writeValueAsString(summary);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "摘要序列化失败");
        }
    }

    public ValidationRun getValidationRunOrThrow(UUID validationRunId) {
        ValidationRunEntity run = runRepository.findById(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND,
                        HttpStatus.NOT_FOUND,
                        "校验运行不存在"));
        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND,
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));
        return toApiModel(run, snapshot.getSnapshotHash());
    }

    public List<ValidationIssue> listIssues(UUID validationRunId) {
        getValidationRunOrThrow(validationRunId); // 不存在则 404
        return issueRepository.findByValidationRunId(validationRunId).stream()
                .map(this::toApiModel)
                .toList();
    }

    private ValidationRun toApiModel(ValidationRunEntity entity, String snapshotHash) {
        ValidationRun model = new ValidationRun();
        model.setId(entity.getId());
        model.setRevisionId(entity.getRevisionId());
        model.setSnapshotHash(snapshotHash);
        model.setRuleSetVersion(entity.getRuleSetVersion());
        model.setStatus(ValidationRun.StatusEnum.fromValue(entity.getStatus()));
        model.setStartedAt(entity.getStartedAt().atOffset(ZoneOffset.UTC));
        if (entity.getFinishedAt() != null) {
            model.setFinishedAt(entity.getFinishedAt().atOffset(ZoneOffset.UTC));
        }
        if (entity.getSummary() != null) {
            model.setSummary(readSummary(entity.getSummary()));
        }
        return model;
    }

    private ValidationSummary readSummary(String json) {
        try {
            return objectMapper.readValue(json, ValidationSummary.class);
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "摘要反序列化失败");
        }
    }

    private ValidationIssue toApiModel(ValidationIssueEntity entity) {
        ValidationIssueAnchor anchor = new ValidationIssueAnchor();
        anchor.setX(entity.getAnchorX());
        anchor.setY(entity.getAnchorY());
        anchor.setZ(entity.getAnchorZ());

        ValidationIssue model = new ValidationIssue();
        model.setId(entity.getId());
        model.setValidationRunId(entity.getValidationRunId());
        model.setCode(entity.getCode());
        model.setSeverity(ValidationIssue.SeverityEnum.fromValue(entity.getSeverity()));
        model.setMessage(entity.getMessage());
        model.setFeatureId(entity.getFeatureId());
        model.setAnchor(anchor);
        return model;
    }
}
