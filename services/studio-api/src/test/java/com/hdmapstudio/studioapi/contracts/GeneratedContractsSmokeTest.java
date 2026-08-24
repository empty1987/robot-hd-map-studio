package com.hdmapstudio.studioapi.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.MapPackage;
import com.hdmapstudio.studioapi.contracts.MapRevision;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import com.hdmapstudio.studioapi.contracts.ValidationIssue;
import com.hdmapstudio.studioapi.contracts.ValidationIssueAnchor;
import com.hdmapstudio.studioapi.contracts.ValidationRun;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GeneratedContractsSmokeTest {

    @Test
    void mapSessionHasStatusAndProjectBinding() {
        MapSession session = new MapSession();
        session.setId(java.util.UUID.randomUUID());
        session.setProjectId(java.util.UUID.randomUUID());
        // MapSession.status 字段类型就是顶层 SessionStatus 枚举
        // (与 contracts schema 名一一对应,验证过 $ref 未被内联拆散)。
        session.setStatus(SessionStatus.ASSET_INGESTED);

        assertThat(session.getStatus()).isEqualTo(SessionStatus.ASSET_INGESTED);
        assertThat(session.getProjectId()).isNotNull();
    }

    @Test
    void pointCloudAssetCarriesHashAndOrigin() {
        PointCloudAsset asset = new PointCloudAsset();
        asset.setSha256("a".repeat(64));

        // CoordinateOrigin 是顶层共享类型,PointCloudAsset/PointCloudManifest/
        // MapProject 的 origin 字段都直接引用它(与 contracts schema 名
        // 一一对应)。x/y/z 在契约里是不带 format 的 number,
        // openapi-generator 默认映射为 BigDecimal,故用 BigDecimal.ZERO
        // 而不是简报示例里的 double 字面量 0.0(mvn compile 报错验证得到
        // 的真实字段签名),断言意图(哈希长度、坐标系 srid 可回读)不变。
        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(4547);
        origin.setX(BigDecimal.ZERO);
        origin.setY(BigDecimal.ZERO);
        origin.setZ(BigDecimal.ZERO);
        asset.setOrigin(origin);

        assertThat(asset.getSha256()).hasSize(64);
        assertThat(asset.getOrigin().getSrid()).isEqualTo(4547);
    }

    @Test
    void mapRevisionCarriesVersionForOptimisticConcurrency() {
        MapRevision revision = new MapRevision();
        revision.setVersion(0L);
        revision.setLockHolderSubject(null);

        // AcquireLockResponse 是独立顶层类型,不是 MapRevision 的字段子集——
        // 获取锁时前端还不知道 revisionId,只能从这个响应里第一次拿到。
        AcquireLockResponse lockResponse = new AcquireLockResponse();
        lockResponse.setVersion(0L);

        // EditOperationInput.payload 生成为 Map<String, Object>(与 ApiError.details
        // 用的自由格式对象是同一种 openapi-generator 映射方式)。
        EditOperationInput operation = new EditOperationInput();
        operation.setType("NOOP");
        operation.setPayload(java.util.Map.of("k", "v"));

        assertThat(revision.getVersion()).isEqualTo(0L);
        assertThat(lockResponse.getVersion()).isEqualTo(0L);
        assertThat(operation.getPayload()).containsEntry("k", "v");
    }

    @Test
    void semanticFeatureAndFeatureRelationCarryFreeFormGeometryAndProperties() {
        // geometry/properties 生成为 Map<String, Object>,与 EditOperationInput.payload
        // 同一种 openapi-generator 自由格式对象映射方式——FeatureModule 在 Java 代码里
        // 做结构性校验,契约层不限定具体子类型的字段形状。
        SemanticFeature feature = new SemanticFeature();
        feature.setFeatureType("CHANNEL");
        feature.setGeometry(java.util.Map.of("type", "LineString"));
        feature.setProperties(java.util.Map.of("widthMeters", 2.5));

        FeatureRelation relation = new FeatureRelation();
        relation.setRelationType("CONNECTS");
        relation.setFromFeatureId(java.util.UUID.randomUUID());
        relation.setToFeatureId(java.util.UUID.randomUUID());

        assertThat(feature.getGeometry()).containsEntry("type", "LineString");
        assertThat(feature.getProperties()).containsEntry("widthMeters", 2.5);
        assertThat(relation.getFromFeatureId()).isNotEqualTo(relation.getToFeatureId());
    }

    @Test
    void pointCloudManifestCarriesThreePotreeUrisNotFlatChunkList() {
        // M0-6:ChunkManifest/ChunkDescriptor(扁平 chunk 列表)已被 PointCloudManifest/
        // PotreeAssetLocation(固定 3 个短时预签名 URL)整体取代,验证新 schema 的
        // 字段形状——尤其是 boundingBox 六元组(供前端初始取景,不依赖八叉树加载完成)
        // 和 potree 三个 URI 字段都能正确回读。
        PotreeAssetLocation potree = new PotreeAssetLocation();
        potree.setMetadataUri("https://minio.local/bucket/potree/metadata.json?sig=abc");
        potree.setOctreeUri("https://minio.local/bucket/potree/octree.bin?sig=abc");
        potree.setHierarchyUri("https://minio.local/bucket/potree/hierarchy.bin?sig=abc");

        PointCloudManifest manifest = new PointCloudManifest();
        manifest.setPointCloudAssetId(java.util.UUID.randomUUID());
        manifest.setSrid(4547);
        manifest.setOrigin(new CoordinateOrigin());
        manifest.setBoundingBox(java.util.List.of(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.valueOf(100), BigDecimal.valueOf(100), BigDecimal.TEN));
        manifest.setPotree(potree);
        manifest.setTrajectory(java.util.List.of());

        assertThat(manifest.getBoundingBox()).hasSize(6);
        assertThat(manifest.getPotree().getOctreeUri()).contains("octree.bin");
    }

    @Test
    void validationSchemasAreGenerated() {
        // M2-1:ValidationRun/ValidationIssue/ValidationIssueAnchor 三个 schema
        // 必须由 openapi-generator 生成为顶层具名类(而非内联散落),
        // status/severity 两个内联枚举生成为内部枚举(StatusEnum/SeverityEnum)。
        ValidationRun run = new ValidationRun();
        run.setStatus(ValidationRun.StatusEnum.RUNNING);
        run.setRuleSetVersion("2026.1");
        assertThat(run.getStatus()).isEqualTo(ValidationRun.StatusEnum.RUNNING);

        ValidationIssueAnchor anchor = new ValidationIssueAnchor();
        anchor.setX(1.0);
        anchor.setY(2.0);
        anchor.setZ(3.0);

        ValidationIssue issue = new ValidationIssue();
        issue.setCode("TOPO-201");
        issue.setSeverity(ValidationIssue.SeverityEnum.BLOCKING);
        issue.setAnchor(anchor);
        assertThat(issue.getAnchor().getZ()).isEqualTo(3.0);

        // 四个新错误码可用:VALIDATION_RUN_NOT_FOUND / VALIDATION_NOT_PASSED /
        // BUILD_FAILED / SNAPSHOT_NOT_FOUND —— 校验模块与构建模块的门禁错误。
        assertThat(ErrorCode.VALIDATION_RUN_NOT_FOUND).isNotNull();
        assertThat(ErrorCode.VALIDATION_NOT_PASSED).isNotNull();
        assertThat(ErrorCode.BUILD_FAILED).isNotNull();
        assertThat(ErrorCode.SNAPSHOT_NOT_FOUND).isNotNull();
    }

    @Test
    void mapPackageModelCompilesAndRoundTrips() {
        // M2-6:MapPackage/MapPackageIssue schema 必须由 openapi-generator 生成为顶层具名类,
        // status 内联枚举生成为内部枚举(StatusEnum{READY, FAILED})。
        var pkg = new MapPackage();
        pkg.setId(UUID.randomUUID());
        pkg.setValidationRunId(UUID.randomUUID());
        pkg.setRevisionId(UUID.randomUUID());
        pkg.setStatus(MapPackage.StatusEnum.READY);
        pkg.setOsmObjectKey("s3://lanelet2/run-1/snap-1.osm");
        pkg.setLanelet2Sha256("a".repeat(64));
        pkg.setPointCloudSha256("b".repeat(64));
        pkg.setRuleSetVersion("2026.1");
        pkg.setIssues(List.of());
        pkg.setCreatedAt(OffsetDateTime.now());

        assertThat(pkg.getStatus()).isEqualTo(MapPackage.StatusEnum.READY);
        assertThat(pkg.getIssues()).isEmpty();
        // MAP_PACKAGE_NOT_FOUND 是 PackageModule 门禁错误码,与 ValidationModule
        // 的 VALIDATION_* 错误码同一枚举,验证其已生成。
        assertThat(ErrorCode.MAP_PACKAGE_NOT_FOUND).isNotNull();
    }
}
