package com.hdmapstudio.studioapi.deployment;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * deployment_job 表的数据访问接口(M3-B Task 4)。
 *
 * <p>方法语义:
 * <ul>
 *   <li>{@link #findByMapPackageId} —— 幂等建单:同一候选包只允许一条工单
 *       (UNIQUE uk_deployment_job_map_package 保证)。</li>
 *   <li>{@link #findDeployingJobsOlderThan} —— 超时扫描:找出 DEPLOYING 且
 *       triggered_at 早于阈值的工单,供调度器判定是否转入回滚。</li>
 * </ul>
 */
public interface DeploymentJobRepository extends CrudRepository<DeploymentJobEntity, UUID> {

    /** 按候选包查工单(幂等建单用)。 */
    Optional<DeploymentJobEntity> findByMapPackageId(UUID mapPackageId);

    /** 超时扫描:DEPLOYING 且 triggered_at 早于阈值的工单。 */
    @Query("""
            SELECT * FROM deployment_job
            WHERE status = 'DEPLOYING' AND triggered_at < :threshold
            """)
    List<DeploymentJobEntity> findDeployingJobsOlderThan(@Param("threshold") Instant threshold);
}
