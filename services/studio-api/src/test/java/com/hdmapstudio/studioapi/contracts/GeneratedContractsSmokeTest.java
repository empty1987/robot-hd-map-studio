package com.hdmapstudio.studioapi.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.MapRevision;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.math.BigDecimal;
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

        // CoordinateOrigin 是顶层共享类型,PointCloudAsset/ChunkManifest/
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
}
