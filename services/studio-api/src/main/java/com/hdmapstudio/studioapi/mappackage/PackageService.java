package com.hdmapstudio.studioapi.mappackage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackage;
import com.hdmapstudio.studioapi.contracts.MapPackageIssue;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import com.hdmapstudio.studioapi.validation.BuildRequest;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotEntity;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotRepository;
import com.hdmapstudio.studioapi.validation.ValidationRunEntity;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PackageModule 业务服务(M2-6 Task 4 核心编排)。
 *
 * <p>与 {@link com.hdmapstudio.studioapi.validation.ValidationService} 平行:各自独立读
 * {@link RevisionSnapshotRepository}/{@link AssetService}/{@link ManifestService},
 * 不产生模块间依赖(设计规格裁决 R2)。本类绝不调用 ValidationService 的私有方法,
 * 快照解析与包围盒读取逻辑在此独立实现一份。
 *
 * <p>单方法单事务——不需要 ValidationService 那样的 TX1/TX2 两段式,因为 MapPackage
 * 没有"先占位 RUNNING 再回填终态"的需求:整个构建是一次同步 HTTP + 一次 INSERT,天然原子
 * (设计规格裁决 R3)。map-worker 系统故障时直接向上抛异常,不落库——READY/FAILED 只对应
 * worker 正常返回的两种业务结论,系统故障不是第三态。
 */
@Service
public class PackageService {

    private static final Logger log = LoggerFactory.getLogger(PackageService.class);

    private static final String STATUS_READY = "READY";
    private static final String STATUS_FAILED = "FAILED";

    private final MapPackageRepository packageRepository;
    private final ValidationRunRepository validationRunRepository;
    private final RevisionSnapshotRepository snapshotRepository;
    private final AssetService assetService;
    private final ManifestService manifestService;
    private final MapWorkerClient mapWorkerClient;
    private final ObjectMapper objectMapper;
    // M3-A Task 5:包构建成功后推进会话状态 VALIDATING → READY_FOR_APPROVAL
    private final SessionService sessionService;
    private final RevisionService revisionService;

    public PackageService(
            MapPackageRepository packageRepository,
            ValidationRunRepository validationRunRepository,
            RevisionSnapshotRepository snapshotRepository,
            AssetService assetService,
            ManifestService manifestService,
            MapWorkerClient mapWorkerClient,
            ObjectMapper objectMapper,
            SessionService sessionService,
            RevisionService revisionService) {
        this.packageRepository = packageRepository;
        this.validationRunRepository = validationRunRepository;
        this.snapshotRepository = snapshotRepository;
        this.assetService = assetService;
        this.manifestService = manifestService;
        this.mapWorkerClient = mapWorkerClient;
        this.objectMapper = objectMapper;
        this.sessionService = sessionService;
        this.revisionService = revisionService;
    }

    /**
     * 对已 PASSED 的 ValidationRun 触发候选包构建。
     *
     * <p>幂等:{@code validation_run_id} 唯一索引保证一个校验运行最多一条记录;
     * 命中已有记录(无论 READY 还是 FAILED)直接返回,不重调 map-worker。
     *
     * <p>系统故障(map-worker 不可达/超时/5xx/反序列化)抛 {@link MapWorkerCallException},
     * 不落库(裁决 R3)——由调用方决定是否重试。
     */
    @Transactional
    public MapPackage build(UUID validationRunId) {
        var existing = packageRepository.findByValidationRunId(validationRunId);
        if (existing.isPresent()) {
            return toApiModel(existing.get());
        }

        ValidationRunEntity run = validationRunRepository.findById(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.NOT_FOUND, "校验运行不存在"));
        if (!"PASSED".equals(run.getStatus())) {
            throw new ApiException(
                    ErrorCode.VALIDATION_NOT_PASSED, HttpStatus.BAD_REQUEST,
                    "校验运行未通过,无法构建(当前状态: " + run.getStatus() + ")");
        }

        RevisionSnapshotEntity snapshot = snapshotRepository.findById(run.getSnapshotId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SNAPSHOT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "校验运行指向的快照不存在"));

        // 组装 BuildRequest:解析快照 source 段(assetId/srid/origin)+ 资产 manifest 包围盒。
        // 读取范式与 ValidationService.buildWorkerRequest 一致,但独立实现(裁决 R2)。
        BuildRequest request;
        UUID assetId;
        String assetSha256;
        try {
            var root = objectMapper.readTree(snapshot.getContent());
            var source = root.get("source");
            assetId = UUID.fromString(source.get("pointCloudAssetId").asText());
            // 哈希链不变量:point_cloud_sha256 必须等于构建时刻 PointCloudAsset.sha256,从资产复制
            PointCloudAsset asset = assetService.getAssetOrThrow(assetId);
            assetSha256 = asset.getSha256();
            if (asset.getManifestUri() == null) {
                throw new IllegalStateException("manifest 尚未生成,无法取包围盒");
            }
            var manifest = manifestService.readManifest(asset.getManifestUri());
            var bbox = manifest.getBoundingBox(); // [minX,minY,minZ,maxX,maxY,maxZ]
            if (bbox == null || bbox.size() < 6) {
                throw new IllegalStateException("manifest 缺少 boundingBox");
            }
            var origin = source.get("origin");
            var meta = new BuildRequest.PointCloudMeta(
                    source.get("srid").asInt(),
                    new BuildRequest.Origin(
                            origin.get("x").asDouble(), origin.get("y").asDouble(), origin.get("z").asDouble()),
                    assetSha256,
                    new BuildRequest.BoundingBox(
                            bbox.get(0).doubleValue(), bbox.get(1).doubleValue(), bbox.get(2).doubleValue(),
                            bbox.get(3).doubleValue(), bbox.get(4).doubleValue(), bbox.get(5).doubleValue()));
            request = new BuildRequest(snapshot.getId(), snapshot.getContent(), meta, validationRunId);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            // 上下文加载失败(快照畸形/manifest 不可读)→ 500,不落库
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "构建上下文加载失败: " + e.getMessage());
        }

        // map-worker 系统故障(MapWorkerCallException 等):不落库,直接向上抛(裁决 R3)。
        // 记日志便于排查(对齐 ValidationService 模式),异常仍传播不落库。
        BuildResponse response;
        try {
            response = mapWorkerClient.build(request);
        } catch (RuntimeException e) {
            log.warn("map-worker 构建失败,不落库,允许重试 validationRunId={}", validationRunId, e);
            throw e;
        }

        MapPackageEntity entity = new MapPackageEntity();
        entity.setId(UUID.randomUUID());
        entity.setValidationRunId(validationRunId);
        entity.setRevisionId(run.getRevisionId());
        entity.setPointCloudAssetId(assetId);
        entity.setPointCloudSha256(assetSha256);
        entity.setRuleSetVersion(run.getRuleSetVersion());
        entity.setCreatedAt(Instant.now());

        if (response.hasIssues()) {
            // map-worker 返回非空 issues(LL2-4xx 业务失败)→ FAILED
            entity.setStatus(STATUS_FAILED);
            entity.setOsmObjectKey(null);
            entity.setLanelet2Sha256(null);
            entity.setIssuesJson(writeIssues(response.issues()));
        } else {
            // 构建成功 → READY,osmObjectKey/lanelet2Sha256 来自 map-worker 响应,不得自行计算
            entity.setStatus(STATUS_READY);
            entity.setOsmObjectKey(response.osmObjectKey());
            entity.setLanelet2Sha256(response.lanelet2Sha256());
            entity.setIssuesJson(null);
        }

        packageRepository.save(entity);

        // 会话状态推进:VALIDATING → READY_FOR_APPROVAL,仅当包 READY。
        // 包 FAILED(LL2-4xx)不推进——无可交付的包,自然不可审批。
        // 与包写入同一事务(本方法已 @Transactional),不出现"包 READY 但会话仍 VALIDATING"。
        if (STATUS_READY.equals(entity.getStatus())) {
            UUID sessionId = revisionService
                    .getRevisionOrThrow(run.getRevisionId())
                    .getSessionId();
            sessionService.markReadyForApproval(sessionId);
        }

        return toApiModel(entity);
    }

    /** 按 validationRunId 查询候选包,不存在抛 MAP_PACKAGE_NOT_FOUND(供 Task 5 Controller 调用)。 */
    public MapPackage getByValidationRunId(UUID validationRunId) {
        MapPackageEntity entity = packageRepository.findByValidationRunId(validationRunId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "该校验运行尚未构建候选包"));
        return toApiModel(entity);
    }

    /** 按包 ID 查询候选包(APP 用寻址方式),不存在抛 MAP_PACKAGE_NOT_FOUND。 */
    public MapPackage getById(UUID mapPackageId) {
        MapPackageEntity entity = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "候选包不存在"));
        return toApiModel(entity);
    }

    /** issues 序列化为 JSON 字符串存 TEXT 列(issuesJson)。 */
    private String writeIssues(List<BuildResponse.Issue> issues) {
        try {
            var models = issues.stream().map(this::toIssueModel).toList();
            return objectMapper.writeValueAsString(models);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "issues 序列化失败");
        }
    }

    /** BuildResponse.Issue → 契约 MapPackageIssue(构建期问题恒为 BLOCKING)。 */
    private MapPackageIssue toIssueModel(BuildResponse.Issue i) {
        var model = new MapPackageIssue();
        model.setCode(i.code());
        model.setSeverity(MapPackageIssue.SeverityEnum.BLOCKING);
        model.setMessage(i.message());
        return model;
    }

    /** issuesJson TEXT 列 → 契约 List<MapPackageIssue>(READY 时 issuesJson 为 null,返回空列表)。 */
    private List<MapPackageIssue> readIssues(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return List.of(objectMapper.readValue(json, MapPackageIssue[].class));
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "issues 反序列化失败");
        }
    }

    /** 实体 → 契约 MapPackage 模型。createdAt 从 Instant 转 OffsetDateTime(UTC)。 */
    private MapPackage toApiModel(MapPackageEntity entity) {
        var model = new MapPackage();
        model.setId(entity.getId());
        model.setValidationRunId(entity.getValidationRunId());
        model.setRevisionId(entity.getRevisionId());
        model.setStatus(MapPackage.StatusEnum.fromValue(entity.getStatus()));
        model.setOsmObjectKey(entity.getOsmObjectKey());
        model.setLanelet2Sha256(entity.getLanelet2Sha256());
        model.setPointCloudSha256(entity.getPointCloudSha256());
        model.setRuleSetVersion(entity.getRuleSetVersion());
        model.setIssues(readIssues(entity.getIssuesJson()));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
}
