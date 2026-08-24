package com.hdmapstudio.studioapi.mappackage;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface MapPackageRepository extends CrudRepository<MapPackageEntity, UUID> {

    /** 幂等检查与查询端点共用:一个 ValidationRun 最多一条记录(V5 迁移唯一索引保证)。 */
    Optional<MapPackageEntity> findByValidationRunId(UUID validationRunId);
}
