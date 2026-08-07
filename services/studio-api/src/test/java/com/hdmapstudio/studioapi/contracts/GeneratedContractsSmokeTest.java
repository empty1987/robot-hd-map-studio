package com.hdmapstudio.studioapi.contracts;

import static org.assertj.core.api.Assertions.assertThat;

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
}
