package com.hdmapstudio.studioapi.feature;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.CreateRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteFeature;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.DeleteRelation;
import com.hdmapstudio.studioapi.feature.FeatureOperationPayloads.UpdateFeature;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * 把 {@code EditOperationInput.payload}(自由格式 {@code Map<String,Object>})解析成
 * FeatureModule 五种操作类型各自的强类型 record(M1-2)。
 *
 * <p>只做结构性检查(字段存在、UUID 格式合法、`relationType` 是已知枚举值);
 * 不校验几何形状或对象是否真实存在——前者是 {@link FeatureStructuralValidator} 的职责,
 * 后者需要查数据库,是 {@code FeatureService} 的职责。
 */
final class FeatureOperationPayloadParser {

    static final Set<String> KNOWN_RELATION_TYPES =
            Set.of("CONNECTS", "BELONGS_TO", "APPLIES_RULE", "ASSOCIATED_TASK");

    private FeatureOperationPayloadParser() {}

    static CreateFeature parseCreateFeature(Map<String, Object> payload) {
        return new CreateFeature(
                requireUuid(payload, "featureId"),
                requireString(payload, "featureType"),
                requireObject(payload, "geometry"),
                requireObject(payload, "properties"));
    }

    static UpdateFeature parseUpdateFeature(Map<String, Object> payload) {
        return new UpdateFeature(
                requireUuid(payload, "featureId"),
                requireObject(payload, "geometry"),
                requireObject(payload, "properties"));
    }

    static DeleteFeature parseDeleteFeature(Map<String, Object> payload) {
        return new DeleteFeature(requireUuid(payload, "featureId"));
    }

    static CreateRelation parseCreateRelation(Map<String, Object> payload) {
        String relationType = requireString(payload, "relationType");
        if (!KNOWN_RELATION_TYPES.contains(relationType)) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "未知的 relationType: " + relationType);
        }
        return new CreateRelation(
                requireUuid(payload, "relationId"),
                relationType,
                requireUuid(payload, "fromFeatureId"),
                requireUuid(payload, "toFeatureId"));
    }

    static DeleteRelation parseDeleteRelation(Map<String, Object> payload) {
        return new DeleteRelation(requireUuid(payload, "relationId"));
    }

    private static UUID requireUuid(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof String s)) {
            throw missingField(key);
        }
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    ErrorCode.FEATURE_VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "payload." + key + " 不是合法的 UUID: " + s);
        }
    }

    private static String requireString(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof String s) || s.isBlank()) {
            throw missingField(key);
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (!(raw instanceof Map)) {
            throw missingField(key);
        }
        return (Map<String, Object>) raw;
    }

    private static ApiException missingField(String key) {
        return new ApiException(
                ErrorCode.FEATURE_VALIDATION_ERROR,
                HttpStatus.BAD_REQUEST,
                "payload 缺少必填字段或字段类型不对: " + key);
    }
}
