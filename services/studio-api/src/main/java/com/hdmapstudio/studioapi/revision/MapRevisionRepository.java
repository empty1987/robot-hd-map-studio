package com.hdmapstudio.studioapi.revision;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * map_revision 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>两个 {@code ...ForUpdate} 查询带 {@code FOR UPDATE} 行锁,供所有**写路径**
 * 使用:锁校验、版本校验、写入这三步必须看到同一份不会被并发请求改动的快照,
 * 否则"读版本 → 比较 → 写版本"之间存在竞态,两个并发批次会双双通过版本校验、
 * 双双写入,而 version 只涨一次(丢失更新)。行锁只在事务内有效,因此调用方
 * 必须带 {@code @Transactional}。只读路径(GET)不需要加锁,继续用 findById。
 *
 * <p>为什么按 sessionId 和按 id 各留一个:取锁端点按会话寻址(首次取锁时调用方
 * 还不知道 revisionId),提交/释放端点按草稿寻址。两条路径都必须加锁——取锁
 * 会整行回写草稿,如果它读的是未加锁的快照,一次心跳续期就能把并发提交刚
 * {@code +1} 的 version 覆盖回旧值。
 *
 * <p>MVP 阶段一个会话只有一个草稿(表上 UNIQUE(session_id) 保证),所以按
 * sessionId 查最多命中一行。
 */
public interface MapRevisionRepository extends CrudRepository<MapRevisionEntity, UUID> {

    Optional<MapRevisionEntity> findBySessionId(UUID sessionId);

    @Query("SELECT * FROM map_revision WHERE id = :id FOR UPDATE")
    Optional<MapRevisionEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT * FROM map_revision WHERE session_id = :sessionId FOR UPDATE")
    Optional<MapRevisionEntity> findBySessionIdForUpdate(@Param("sessionId") UUID sessionId);
}
