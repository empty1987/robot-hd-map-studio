package com.hdmapstudio.studioapi.feature;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * feature_relation 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByFromFeatureIdOrToFeatureId(UUID, UUID)} 供 {@code DELETE_FEATURE}
 * 级联软删除时查找所有引用该对象的关系(调用时两个参数传同一个 featureId)。
 */
public interface FeatureRelationRepository extends CrudRepository<FeatureRelationEntity, UUID> {
    List<FeatureRelationEntity> findByRevisionIdAndDeletedAtIsNull(UUID revisionId);

    List<FeatureRelationEntity> findByFromFeatureIdOrToFeatureId(UUID fromFeatureId, UUID toFeatureId);
}
