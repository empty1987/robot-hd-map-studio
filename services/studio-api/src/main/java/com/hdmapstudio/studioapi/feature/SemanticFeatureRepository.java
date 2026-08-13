package com.hdmapstudio.studioapi.feature;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * semantic_feature 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByRevisionIdAndDeletedAtIsNull(UUID)} 供 GET 查询端点与
 * {@code FeatureService} 内部的"引用对象是否存在/未删除"校验共同复用。
 */
public interface SemanticFeatureRepository extends CrudRepository<SemanticFeatureEntity, UUID> {
    List<SemanticFeatureEntity> findByRevisionIdAndDeletedAtIsNull(UUID revisionId);
}
