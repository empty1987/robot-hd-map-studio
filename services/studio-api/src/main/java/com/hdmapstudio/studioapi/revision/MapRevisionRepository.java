package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * map_revision 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findBySessionId(UUID)} 是派生查询方法:MVP 阶段一个会话只有
 * 一个草稿(表上有 UNIQUE(session_id) 约束保证),用于"获取锁时若草稿不存在则创建"。
 *
 * <p>{@link #findByIdForUpdate(UUID)} 带 {@code FOR UPDATE} 行锁,供所有**写路径**
 * 使用:锁校验、版本校验、写入这三步必须看到同一份不会被并发请求改动的快照,
 * 否则"读版本 → 比较 → 写版本"之间存在竞态,两个并发批次会双双通过版本校验、
 * 双双写入,而 version 只涨一次(丢失更新)。行锁只在事务内有效,因此调用方
 * 必须带 {@code @Transactional}。只读路径(GET)不需要加锁,继续用 findById。
 */
public interface MapRevisionRepository extends CrudRepository<MapRevisionEntity, UUID> {

    Optional<MapRevisionEntity> findBySessionId(UUID sessionId);

    @Query("SELECT * FROM map_revision WHERE id = :id FOR UPDATE")
    Optional<MapRevisionEntity> findByIdForUpdate(@Param("id") UUID id);
}
