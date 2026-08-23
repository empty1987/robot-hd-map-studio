package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/** validation_issue 表的数据访问接口(Spring Data JDBC)。 */
public interface ValidationIssueRepository extends CrudRepository<ValidationIssueEntity, UUID> {
    List<ValidationIssueEntity> findByValidationRunId(UUID validationRunId);
}
