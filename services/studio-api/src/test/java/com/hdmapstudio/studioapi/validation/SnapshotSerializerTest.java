package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 快照规范化序列化的确定性测试(M2-1)。
 *
 * <p>核心不变量:同样的草稿内容,无论调用多少次、对象以什么顺序传入、properties
 * 的键以什么顺序构造,都必须产出**逐字节相同**的 JSON 和哈希。这是整条哈希链
 * (PointCloudAsset.sha256 → revisionSnapshotHash → lanelet2Sha256 → 包清单)
 * 的地基,一旦不确定,"校验通过的内容"和"构建的内容"就无法证明是同一份。
 */
class SnapshotSerializerTest {

    private final SnapshotSerializer serializer = new SnapshotSerializer(new ObjectMapper());

    private static final UUID REVISION_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ASSET_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private SnapshotSerializer.SnapshotContext context() {
        return new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", 4547,
                new BigDecimal("1.0"), new BigDecimal("2.0"), new BigDecimal("3.0"));
    }

    private SemanticFeature feature(UUID id, String type, Map<String, Object> properties) {
        SemanticFeature f = new SemanticFeature();
        f.setId(id);
        f.setRevisionId(REVISION_ID);
        f.setFeatureType(type);
        f.setGeometry(Map.of("type", "Point", "coordinates", List.of(1.0, 2.0, 3.0)));
        f.setProperties(properties);
        f.setCreatedAt(OffsetDateTime.of(2026, 8, 23, 10, 0, 0, 0, ZoneOffset.UTC));
        f.setUpdatedAt(OffsetDateTime.of(2026, 8, 23, 10, 0, 0, 0, ZoneOffset.UTC));
        return f;
    }

    @Test
    void sameContentProducesIdenticalJsonAcrossCalls() {
        var f = feature(UUID.fromString("33333333-3333-3333-3333-333333333333"), "WAYPOINT",
                Map.of("taskType", "PATROL_POINT", "label", "wp-1"));

        String first = serializer.serialize(List.of(f), List.of(), context());
        String second = serializer.serialize(List.of(f), List.of(), context());

        assertThat(first).isEqualTo(second);
    }

    @Test
    void featureOrderDoesNotAffectOutput() {
        var a = feature(UUID.fromString("33333333-3333-3333-3333-333333333333"), "WAYPOINT",
                Map.of("label", "a"));
        var b = feature(UUID.fromString("44444444-4444-4444-4444-444444444444"), "WAYPOINT",
                Map.of("label", "b"));

        String ab = serializer.serialize(List.of(a, b), List.of(), context());
        String ba = serializer.serialize(List.of(b, a), List.of(), context());

        assertThat(ab).isEqualTo(ba);
    }

    @Test
    void propertyKeyInsertionOrderDoesNotAffectOutput() {
        // 用 LinkedHashMap 显式构造两种不同的键插入顺序
        var ordered1 = new java.util.LinkedHashMap<String, Object>();
        ordered1.put("alpha", 1);
        ordered1.put("beta", 2);

        var ordered2 = new java.util.LinkedHashMap<String, Object>();
        ordered2.put("beta", 2);
        ordered2.put("alpha", 1);

        var id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String first = serializer.serialize(List.of(feature(id, "WAYPOINT", ordered1)), List.of(), context());
        String second = serializer.serialize(List.of(feature(id, "WAYPOINT", ordered2)), List.of(), context());

        assertThat(first).isEqualTo(second);
    }

    @Test
    void differentContentProducesDifferentHash() {
        var id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String a = serializer.serialize(List.of(feature(id, "WAYPOINT", Map.of("label", "a"))), List.of(), context());
        String b = serializer.serialize(List.of(feature(id, "WAYPOINT", Map.of("label", "b"))), List.of(), context());

        assertThat(serializer.sha256(a)).isNotEqualTo(serializer.sha256(b));
    }

    @Test
    void sha256IsLowercaseHexOf64Chars() {
        String json = serializer.serialize(List.of(), List.of(), context());
        String hash = serializer.sha256(json);

        assertThat(hash).hasSize(64);
        assertThat(hash).matches("[0-9a-f]{64}");
    }

    @Test
    void emptyDraftStillSerializesDeterministically() {
        String first = serializer.serialize(List.of(), List.of(), context());
        String second = serializer.serialize(List.of(), List.of(), context());

        assertThat(first).isEqualTo(second);
        assertThat(serializer.sha256(first)).isEqualTo(serializer.sha256(second));
    }

    @Test
    void bigDecimalScaleDoesNotAffectHash() {
        // 1.0 与 1.00 数值相等但 BigDecimal.toString() 不同。坐标基准来自
        // AssetService.toApiModel 的 BigDecimal.valueOf(double),标度取决于
        // double 的十进制表示,同一个原点在不同调用路径下可能带不同标度。
        // 若不规范化,同一份草稿会因为标度差异产生不同哈希——哈希链直接失效。
        var scaled = new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", 4547,
                new BigDecimal("1.00"), new BigDecimal("2.000"), new BigDecimal("3.0"));

        String withScale1 = serializer.serialize(List.of(), List.of(), context());
        String withScale2 = serializer.serialize(List.of(), List.of(), scaled);

        assertThat(serializer.sha256(withScale1)).isEqualTo(serializer.sha256(withScale2));
    }

    @Test
    void bigDecimalInPropertiesDoesNotBreakHash() {
        // 当前 FeatureService.readJson 用默认 ObjectMapper,数值反序列化为 Double/Integer,
        // properties 不含 BigDecimal。但若未来启用 USE_BIG_DECIMAL_FOR_FLOATS,properties
        // 里的 BigDecimal 会绕过 origin 的 canonicalDecimal——此处用显式 BigDecimal 构造
        // properties,验证叶子防御路径:同值不同标度(1.0 vs 1.00)必须产出相同哈希。
        var id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        var scale1 = feature(id, "WAYPOINT", Map.of("value", new BigDecimal("1.0")));
        var scale2 = feature(id, "WAYPOINT", Map.of("value", new BigDecimal("1.00")));

        String h1 = serializer.sha256(serializer.serialize(List.of(scale1), List.of(), context()));
        String h2 = serializer.sha256(serializer.serialize(List.of(scale2), List.of(), context()));

        assertThat(h1).isEqualTo(h2);
    }

    @Test
    void nullOriginDoesNotCrash() {
        // 资产可能尚未写入坐标基准(理论上被 ASSET_COORDINATE_ORIGIN_MISSING 挡住,
        // 但序列化器不应假设上游一定校验过)
        var noOrigin = new SnapshotSerializer.SnapshotContext(
                REVISION_ID, ASSET_ID, "abc123", null, null, null, null);

        String json = serializer.serialize(List.of(), List.of(), noOrigin);

        assertThat(json).isNotBlank();
        assertThat(serializer.sha256(json)).hasSize(64);
    }
}
