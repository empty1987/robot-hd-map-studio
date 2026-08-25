package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/** revision_snapshot 表的数据访问接口(Spring Data JDBC)。 */
public interface RevisionSnapshotRepository extends CrudRepository<RevisionSnapshotEntity, UUID> {}
