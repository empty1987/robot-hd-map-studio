package com.hdmapstudio.studioapi.session;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * map_session 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>{@link #findByIdForUpdate(UUID)} 带 {@code FOR UPDATE} 行锁:
 * RevisionModule 首次为某会话创建草稿时,"查草稿是否存在 → 不存在则插入"
 * 这两步之间存在竞态(两个编辑者同时抢锁会双双插入,撞 UNIQUE(session_id)
 * 变成 500)。由于此时草稿行还不存在、无法锁草稿,改为先锁住**会话行**作为
 * 串行化点。行锁只在事务内有效,调用方必须带 {@code @Transactional}。
 */
public interface MapSessionRepository extends CrudRepository<MapSessionEntity, UUID> {

    @Query("SELECT * FROM map_session WHERE id = :id FOR UPDATE")
    Optional<MapSessionEntity> findByIdForUpdate(@Param("id") UUID id);
}
