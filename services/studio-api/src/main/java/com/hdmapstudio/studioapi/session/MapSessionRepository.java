package com.hdmapstudio.studioapi.session;

import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * map_session 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>M0 仅需 CRUD 基础操作,无需自定义查询。
 */
public interface MapSessionRepository extends CrudRepository<MapSessionEntity, UUID> {}
