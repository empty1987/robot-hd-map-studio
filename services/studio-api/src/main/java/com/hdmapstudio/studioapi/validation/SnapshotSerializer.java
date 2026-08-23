package com.hdmapstudio.studioapi.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.FeatureRelation;
import com.hdmapstudio.studioapi.contracts.SemanticFeature;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 草稿快照的规范化序列化与哈希(M2-1)。
 *
 * <p>"规范化"意味着同样的内容必然产出逐字节相同的 JSON:对象按 id 排序、所有
 * JSON 对象的键按字典序排序、时间统一为 UTC ISO-8601。这是哈希链
 * (PointCloudAsset.sha256 → revisionSnapshotHash → lanelet2Sha256 → 包清单)
 * 能成立的前提——哈希不确定,就无法证明"校验通过的内容"与"构建的内容"是同一份。
 *
 * <p>本类是纯函数式的,不持有任何可变状态,可直接 {@code new} 出来单测,不需要
 * Spring 上下文。标注 {@code @Component} 只是为了让 ValidationService 能注入。
 */
@Component
public class SnapshotSerializer {

    private final ObjectMapper objectMapper;

    public SnapshotSerializer(ObjectMapper objectMapper) {
        // 复制一份并开启键排序,不改动传入的共享 ObjectMapper——那个实例被整个
        // 应用的 HTTP 序列化共用,在这里改它的全局配置会影响所有 API 响应。
        this.objectMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    /**
     * 快照的上下文信息:让快照自身携带哈希链上游的事实,而不只是几何对象。
     * 这样 Worker 拿到快照就有判定 INPUT-0xx 所需的全部输入,不必回查数据库。
     */
    public record SnapshotContext(
            UUID revisionId,
            UUID pointCloudAssetId,
            String pointCloudSha256,
            Integer srid,
            BigDecimal originX,
            BigDecimal originY,
            BigDecimal originZ) {}

    /**
     * BigDecimal 规范化为字符串。
     *
     * <p>必须做这一步:BigDecimal 的 toString() 保留标度,数值相等的 1.0 与 1.00
     * 会产生不同字符串,进而产生不同哈希。stripTrailingZeros() 去掉尾随零统一标度,
     * toPlainString() 避免大数/小数被写成科学计数法(1E+2)。
     */
    private String canonicalDecimal(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    /** 序列化为规范化 JSON。 */
    public String serialize(
            List<SemanticFeature> features,
            List<FeatureRelation> relations,
            SnapshotContext context) {

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", "1.0");
        root.put("revisionId", context.revisionId().toString());

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("pointCloudAssetId", context.pointCloudAssetId().toString());
        source.put("pointCloudSha256", context.pointCloudSha256());
        source.put("srid", context.srid());
        // origin 展开为三个标量,与契约 CoordinateOrigin 的 {srid,x,y,z} 形状一致。
        // 写成规范化字符串而不是原始 BigDecimal:标度差异(1.0 vs 1.00)不能影响哈希。
        Map<String, Object> origin = new LinkedHashMap<>();
        origin.put("x", canonicalDecimal(context.originX()));
        origin.put("y", canonicalDecimal(context.originY()));
        origin.put("z", canonicalDecimal(context.originZ()));
        source.put("origin", origin);
        root.put("source", source);

        // 按 id 排序:数据库返回顺序不保证稳定,不排序会让同样内容产生不同哈希
        root.put("features", features.stream()
                .sorted(Comparator.comparing(f -> f.getId().toString()))
                .map(this::featureToCanonicalMap)
                .toList());

        root.put("relations", relations.stream()
                .sorted(Comparator.comparing(r -> r.getId().toString()))
                .map(this::relationToCanonicalMap)
                .toList());

        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "快照序列化失败");
        }
    }

    private Map<String, Object> featureToCanonicalMap(SemanticFeature f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId().toString());
        m.put("featureType", f.getFeatureType());
        m.put("geometry", sortKeysDeep(f.getGeometry()));
        m.put("properties", sortKeysDeep(f.getProperties()));
        return m;
    }

    private Map<String, Object> relationToCanonicalMap(FeatureRelation r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId().toString());
        m.put("relationType", r.getRelationType());
        m.put("fromFeatureId", r.getFromFeatureId().toString());
        m.put("toFeatureId", r.getToFeatureId().toString());
        return m;
    }

    /**
     * 递归把所有 Map 换成 TreeMap(键字典序)。
     *
     * <p>纵深防御:即使上层 ObjectMapper 的 {@code ORDER_MAP_ENTRIES_BY_KEYS} 配置
     * 被移除或绕过,TreeMap 仍保证键有序。两者叠加不改变正确性,只是多一道保险。
     */
    private Object sortKeysDeep(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), sortKeysDeep(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            // 数组顺序是几何语义的一部分(折线顶点顺序),绝不能排序,只递归处理元素
            return list.stream().map(this::sortKeysDeep).toList();
        }
        // 叶子防御:若未来启用 USE_BIG_DECIMAL_FOR_FLOATS,properties 中的 BigDecimal
        // 会绕过 canonicalDecimal,而 Jackson 序列化 BigDecimal.toString() 保留标度
        // (1.0 ≠ 1.00),静默破坏哈希链。此处统一规范化,闭合该失效路径。
        if (value instanceof BigDecimal bd) {
            return canonicalDecimal(bd);
        }
        return value;
    }

    /** 计算 sha256,返回 64 位小写十六进制。 */
    public String sha256(String canonicalJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 强制要求支持的算法,走到这里说明 JVM 有严重问题
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
