package com.hdmapstudio.studioapi.approval;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface ApprovalRepository extends CrudRepository<ApprovalEntity, UUID> {

    /** 当前生效决议(V6 部分唯一索引 WHERE superseded=false 保证最多一条)。 */
    Optional<ApprovalEntity> findByMapPackageIdAndSupersededFalse(UUID mapPackageId);

    /** 决议历史,最新在前(审计用)。 */
    List<ApprovalEntity> findByMapPackageIdOrderByDecidedAtDesc(UUID mapPackageId);
}
