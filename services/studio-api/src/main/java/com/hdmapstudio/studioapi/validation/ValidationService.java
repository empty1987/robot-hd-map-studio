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
import com.hdmapstudio.studioapi.feature.FeatureService;
import com.hdmapstudio.studioapi.revision.MapRevisionEntity;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    /** 规则集版本。规则变更时递增,写进 ValidationRun 与包清单,保证结论可追溯。 */
    public static final String RULE_SET_VERSION = "2026.1";

    private static final String STATUS_RUNNING = "RUNNING";

    private final SessionService sessionService;
    private final RevisionService revisionService;
    private final FeatureService featureService;
    private final AssetService assetService;
    private final SnapshotSerializer snapshotSerializer;
    private final RevisionSnapshotRepository snapshotRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationIssueRepository issueRepository;
    private final ObjectMapper objectMapper;

    public ValidationService(
            SessionService sessionService,
            RevisionService revisionService,
            FeatureService featureService,
            AssetService assetService,
            SnapshotSerializer snapshotSerializer,
            RevisionSnapshotRepository snapshotRepository,
            ValidationRunRepository runRepository,
            ValidationIssueRepository issueRepository,
            ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.revisionService = revisionService;
        this.featureService = featureService;
        this.assetService = assetService;
        this.snapshotSerializer = snapshotSerializer;
        this.snapshotRepository = snapshotRepository;
        this.runRepository = runRepository;
        this.issueRepository = issueRepository;
        this.objectMapper = objectMapper;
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

        return toApiModel(run, snapshotHash);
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
