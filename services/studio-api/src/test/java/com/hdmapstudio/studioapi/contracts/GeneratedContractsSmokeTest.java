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
        // 注意:openapi-generator 7.8.0 处理本仓库的 OpenAPI 3.1 契约时,
        // 会把 $ref 到顶层 SessionStatus 枚举的属性内联为 MapSession 的
        // 嵌套类型 MapSession.StatusEnum(顶层 SessionStatus.java 仍会生成,
        // 但未被 MapSession 引用)。这是本机验证到的真实生成结果,
        // 因此这里改用 MapSession.StatusEnum,而不是简报里假设的顶层 SessionStatus。
        session.setStatus(MapSession.StatusEnum.ASSET_INGESTED);

        assertThat(session.getStatus()).isEqualTo(MapSession.StatusEnum.ASSET_INGESTED);
        assertThat(session.getProjectId()).isNotNull();
    }

    @Test
    void pointCloudAssetCarriesHashAndOrigin() {
        PointCloudAsset asset = new PointCloudAsset();
        asset.setSha256("a".repeat(64));

        // 注意:同上原因,CoordinateOrigin 被 openapi-generator 按结构去重后
        // 复用了首次出现处(CreateMapProjectRequest.origin)生成的类名
        // CreateMapProjectRequestOrigin,PointCloudAsset/ChunkManifest 的
        // origin 字段实际类型都是它,而不是简报假设的顶层 CoordinateOrigin。
        // 字段语义(srid/x/y/z)与契约一致,故此处按真实签名调整调用方式,
        // 断言意图(哈希长度、坐标系 srid 可回读)保持不变。
        CreateMapProjectRequestOrigin origin = new CreateMapProjectRequestOrigin();
        origin.setSrid(4547);
        origin.setX(BigDecimal.ZERO);
        origin.setY(BigDecimal.ZERO);
        origin.setZ(BigDecimal.ZERO);
        asset.setOrigin(origin);

        assertThat(asset.getSha256()).hasSize(64);
        assertThat(asset.getOrigin().getSrid()).isEqualTo(4547);
    }
}
