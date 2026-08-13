package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * edit_operation 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findFirstByRevisionIdOrderBySequenceDesc(UUID)} 用于提交新批次时
 * 确定下一个 sequence 起始值。{@link #findAllById(Iterable)}(继承自
 * CrudRepository)用于按 operationId 批量查询哪些操作已经存在,支撑幂等去重。
 */
public interface EditOperationRepository extends CrudRepository<EditOperationEntity, UUID> {
    Optional<EditOperationEntity> findFirstByRevisionIdOrderBySequenceDesc(UUID revisionId);
}
