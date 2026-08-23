package com.hdmapstudio.studioapi.feature;

import java.util.Map;
import java.util.UUID;

/**
 * FeatureModule 五种操作类型对应的已解析 payload 形状(M1-2)。
 *
 * <p>由 {@link FeatureOperationPayloadParser} 从 {@code EditOperationInput.payload}
 * (自由格式 {@code Map<String,Object>})解析而来,只做"字段是否存在、类型是否对"的
 * 结构性检查,不做几何/属性的深层校验(那是 {@link FeatureStructuralValidator} 的职责)。
 */
final class FeatureOperationPayloads {

    private FeatureOperationPayloads() {}

    record CreateFeature(
            UUID featureId, String featureType, Map<String, Object> geometry, Map<String, Object> properties) {}

    record UpdateFeature(UUID featureId, Map<String, Object> geometry, Map<String, Object> properties) {}

    record DeleteFeature(UUID featureId) {}

    record CreateRelation(UUID relationId, String relationType, UUID fromFeatureId, UUID toFeatureId) {}

    record DeleteRelation(UUID relationId) {}
}
