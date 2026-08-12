package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * map_revision 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findBySessionId(UUID)} 是派生查询方法:MVP 阶段一个会话只有
 * 一个草稿(表上有 UNIQUE(session_id) 约束保证),用于"获取锁时若草稿不存在则创建"。
 */
public interface MapRevisionRepository extends CrudRepository<MapRevisionEntity, UUID> {
    Optional<MapRevisionEntity> findBySessionId(UUID sessionId);
}
