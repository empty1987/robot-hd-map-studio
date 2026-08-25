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

    /**
     * 带行锁查工单(FOR UPDATE,回执处理用)。
     *
     * <p>回执可能并发到达(release-agent 重传 + 超时扫描同时跑),用 FOR UPDATE 锁行
     * 串行化处理,避免成功/失败回执竞态导致终态不一致。对齐
     * {@link com.hdmapstudio.studioapi.session.MapSessionRepository#findByIdForUpdate} 模式。
     * 必须在 {@code @Transactional} 内调用。
     */
    @Query("SELECT * FROM deployment_job WHERE id = :id FOR UPDATE")
    Optional<DeploymentJobEntity> findByIdForUpdate(@Param("id") UUID id);

    /** 超时扫描:DEPLOYING 且 triggered_at 早于阈值的工单。 */
    @Query("""
            SELECT * FROM deployment_job
            WHERE status = 'DEPLOYING' AND triggered_at < :threshold
            """)
    List<DeploymentJobEntity> findDeployingJobsOlderThan(@Param("threshold") Instant threshold);

    /**
     * 查指定会话最近一条 DELIVERED 工单(固化回滚源用)。
     *
     * <p>建单时查"当前稳定包":最近一次发布成功的工单的 current_stable_package_id,
     * 固化为新工单的 previous_stable_package_id(永不改变)。首次发布无 DELIVERED
     * 工单 → 返回 empty,previous 为 NULL。
     */
    @Query("""
            SELECT * FROM deployment_job
            WHERE map_session_id = :sessionId AND status = 'DELIVERED'
            ORDER BY completed_at DESC
            LIMIT 1
            """)
    Optional<DeploymentJobEntity> findTopDeliveredByMapSessionIdOrderByCompletedAtDesc(
            @Param("sessionId") UUID sessionId);
}
