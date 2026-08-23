package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * validation_run 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByRevisionIdOrderByStartedAtDesc} 供"这个草稿最近一次校验结果是什么"
 * 这类查询使用(M2-4 前端进入会话时需要恢复上次校验状态)。
 */
public interface ValidationRunRepository extends CrudRepository<ValidationRunEntity, UUID> {
    List<ValidationRunEntity> findByRevisionIdOrderByStartedAtDesc(UUID revisionId);
}
