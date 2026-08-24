package com.hdmapstudio.studioapi.mappackage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackage;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerCallException;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotEntity;
import com.hdmapstudio.studioapi.validation.RevisionSnapshotRepository;
import com.hdmapstudio.studioapi.validation.ValidationRunEntity;
import com.hdmapstudio.studioapi.validation.ValidationRunRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * PackageService 单元测试(M2-6 Task 4)。
 *
 * <p>覆盖三条核心路径:幂等命中已有记录直接返回 / 非 PASSED 拒绝 / map-worker 系统故障不落库。
 * 装配风格照抄 {@code ValidationServiceTest}:@Mock 字段 + 手动 new 构造服务(裁决 R2:不依赖 ValidationService)。
 * 这里用真实 {@link ObjectMapper} 而非 mock,使快照 JSON 解析在测试中真实跑通,避免过度打桩。
 */
@ExtendWith(MockitoExtension.class)
class PackageServiceTest {

    @Mock private MapPackageRepository packageRepository;
    @Mock private ValidationRunRepository validationRunRepository;
    @Mock private RevisionSnapshotRepository snapshotRepository;
    @Mock private AssetService assetService;
    @Mock private ManifestService manifestService;
    @Mock private MapWorkerClient mapWorkerClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private UUID validationRunId;
    private UUID snapshotId;
    private UUID revisionId;
    private UUID assetId;

    @BeforeEach
    void setUp() {
        validationRunId = UUID.randomUUID();
        snapshotId = UUID.randomUUID();
        revisionId = UUID.randomUUID();
        assetId = UUID.randomUUID();
    }

    /** 幂等:已有记录(无论 READY 还是 FAILED)直接返回,不重调 worker。 */
    @Test
    void build_returnsExistingRecordWithoutCallingWorker_whenAlreadyBuilt() {
        var existing = new MapPackageEntity();
        existing.setId(UUID.randomUUID());
        existing.setValidationRunId(validationRunId);
        existing.setRevisionId(revisionId);
        existing.setStatus("READY");
        existing.setOsmObjectKey("s3://lanelet2/x.osm");
        existing.setLanelet2Sha256("a".repeat(64));
        existing.setPointCloudSha256("b".repeat(64));
        existing.setRuleSetVersion("2026.1");
        existing.setCreatedAt(Instant.now());
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.of(existing));

        var service = newService();
        MapPackage result = service.build(validationRunId);

        assertThat(result.getStatus()).isEqualTo(MapPackage.StatusEnum.READY);
        assertThat(result.getOsmObjectKey()).isEqualTo("s3://lanelet2/x.osm");
        verifyNoInteractions(mapWorkerClient);
    }

    /** 非 PASSED(BLOCKED/FAILED/RUNNING)一律拒绝,抛 VALIDATION_NOT_PASSED。 */
    @Test
    void build_rejectsWhenValidationRunNotPassed() {
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.empty());
        var run = new ValidationRunEntity(validationRunId, revisionId, snapshotId,
                "2026.1", "BLOCKED", null, Instant.now(), Instant.now());
        when(validationRunRepository.findById(validationRunId)).thenReturn(Optional.of(run));

        var service = newService();
        assertThatThrownBy(() -> service.build(validationRunId))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.VALIDATION_NOT_PASSED));
    }

    /** map-worker 系统故障(网络/超时/5xx):不落库,直接向上抛(裁决 R3)。 */
    @Test
    void build_throwsWhenMapWorkerCallFails() {
        when(packageRepository.findByValidationRunId(validationRunId)).thenReturn(Optional.empty());
        var run = new ValidationRunEntity(validationRunId, revisionId, snapshotId,
                "2026.1", "PASSED", null, Instant.now(), Instant.now());
        when(validationRunRepository.findById(validationRunId)).thenReturn(Optional.of(run));

        var snapshot = new RevisionSnapshotEntity(snapshotId, revisionId, "deadbeef", validSnapshotContent(), Instant.now());
        when(snapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));

        var asset = new PointCloudAsset();
        asset.setSha256("c".repeat(64));
        asset.setManifestUri("s3://bucket/manifest.json");
        when(assetService.getAssetOrThrow(assetId)).thenReturn(asset);

        var manifest = new PointCloudManifest();
        manifest.setBoundingBox(List.of(
                BigDecimal.valueOf(0.0), BigDecimal.valueOf(0.0), BigDecimal.valueOf(0.0),
                BigDecimal.valueOf(10.0), BigDecimal.valueOf(10.0), BigDecimal.valueOf(5.0)));
        when(manifestService.readManifest("s3://bucket/manifest.json")).thenReturn(manifest);

        when(mapWorkerClient.build(any())).thenThrow(new MapWorkerCallException("超时", new RuntimeException()));

        var service = newService();
        assertThatThrownBy(() -> service.build(validationRunId))
                .isInstanceOf(MapWorkerCallException.class);
        // 系统故障不落库(裁决 R3):绝不能 save 任何记录
        org.mockito.Mockito.verify(packageRepository, never()).save(any());
    }

    /** 用真实 ObjectMapper 解析的合法快照 JSON,含 source 段(assetId/srid/origin/sha256)。 */
    private String validSnapshotContent() {
        return """
                {
                  "source": {
                    "pointCloudAssetId": "%s",
                    "srid": 32650,
                    "origin": {"x": 1.0, "y": 2.0, "z": 3.0},
                    "pointCloudSha256": "%s"
                  },
                  "features": [],
                  "relations": []
                }""".formatted(assetId, "c".repeat(64));
    }

    private PackageService newService() {
        return new PackageService(
                packageRepository,
                validationRunRepository,
                snapshotRepository,
                assetService,
                manifestService,
                mapWorkerClient,
                objectMapper);
    }
}
