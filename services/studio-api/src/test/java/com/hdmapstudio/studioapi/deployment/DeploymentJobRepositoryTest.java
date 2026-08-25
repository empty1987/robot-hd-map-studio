package com.hdmapstudio.studioapi.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;

/**
 * DeploymentJobRepository 集成测试(M3-B Task 4,真实 PostGIS)。
 *
 * <p>装配照抄 {@code FlywayMigrationTest} 的 {@code @SpringBootTest} +
 * {@code PostgresTestContainerConfig} 模式(而非简报里的 @JdbcTest——@JdbcTest 不跑
 * Flyway 迁移,表结构不存在,无法测试)。用 JdbcTemplate 直接造 FK 链路
 * (map_project → point_cloud_asset → map_session → map_revision →
 * revision_snapshot → validation_run → map_package),拿到真实 packageId +
 * sessionId 后再测 Repository 存取。
 *
 * <p>{@code createValidMapPackageRow} / {@code createValidDeploymentFixture} 复制自
 * {@code FlywayMigrationTest}(那里是 private,无法跨类复用;复制而非提取共享类是
 * 本仓库既有约定,保持一致)。
 */
@SpringBootTest
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class DeploymentJobRepositoryTest {

    @Autowired private DeploymentJobRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    /** 新建 CREATED 工单 → INSERT → findByMapPackageId 查回。 */
    @Test
    void save_insertsNewEntity_andFindByMapPackageIdReturnsIt() {
        DeploymentFixture fixture = createValidDeploymentFixture();

        var job = new DeploymentJobEntity();
        job.setId(UUID.randomUUID());
        job.setMapPackageId(fixture.packageId());
        job.setMapSessionId(fixture.sessionId());
        job.setStatus("CREATED"); // CREATED 态 current_stable_package_id 必须 NULL(CHECK 约束)
        job.setTriggeredAt(null); // CREATED 尚未触发 release-agent
        job.setCreatedAt(Instant.now());

        repository.save(job);

        var found = repository.findByMapPackageId(fixture.packageId());
        assertThat(found).isPresent();
        assertThat(found.get().getId()).isEqualTo(job.getId());
        assertThat(found.get().getStatus()).isEqualTo("CREATED");
        assertThat(found.get().getMapSessionId()).isEqualTo(fixture.sessionId());
        assertThat(found.get().getCurrentStablePackageId()).isNull();
        // 查回的实体 isNew=false,符合 Persistable 语义(后续 save 走 UPDATE)
        assertThat(found.get().isNew()).isFalse();
    }

    /**
     * CHECK 约束:DELIVERED 态 current_stable_package_id 必须等于 map_package_id。
     * 留 NULL 应被 chk_deployment_job_stable_packages 拒绝。
     *
     * <p>FlywayMigrationTest 已覆盖此约束的 jdbcTemplate 直插路径,这里额外覆盖
     * repository.save() 路径,确认 Spring Data JDBC 把底层约束违约包装进
     * DbActionExecutionException(cause 为 DataAccessException 族)。
     */
    @Test
    void checkConstraintRejectsDeliveredWithoutCurrentStablePackage() {
        DeploymentFixture fixture = createValidDeploymentFixture();

        var bad = new DeploymentJobEntity();
        bad.setId(UUID.randomUUID());
        bad.setMapPackageId(fixture.packageId());
        bad.setMapSessionId(fixture.sessionId());
        bad.setStatus("DELIVERED"); // DELIVERED + current NULL → 违反 CHECK
        bad.setTriggeredAt(Instant.now());
        bad.setCompletedAt(Instant.now());
        bad.setCreatedAt(Instant.now());
        // currentStablePackageId 故意留 null

        // Spring Data JDBC 把底层约束违约(DataAccessException 族)包装进
        // DbActionExecutionException(继承 RuntimeException)后抛出,故断言 cause。
        assertThatThrownBy(() -> repository.save(bad))
                .hasCauseInstanceOf(DataAccessException.class);
    }

    /**
     * 超时扫描:插两条 DEPLOYING 工单(各绑不同 map_package,避免 UNIQUE 约束),
     * 一条 triggered_at 在过去、一条在未来,只返回过去那条。
     */
    @Test
    void findDeployingJobsOlderThan_returnsOnlyStaleDeployingJobs() {
        DeploymentFixture fixtureA = createValidDeploymentFixture();
        DeploymentFixture fixtureB = createValidDeploymentFixture();

        Instant now = Instant.now();
        Instant staleThreshold = now.minus(1, ChronoUnit.MINUTES);

        // 过期工单:triggered_at 早于阈值 → 应被扫描到
        var staleJob = new DeploymentJobEntity();
        staleJob.setId(UUID.randomUUID());
        staleJob.setMapPackageId(fixtureA.packageId());
        staleJob.setMapSessionId(fixtureA.sessionId());
        staleJob.setStatus("DEPLOYING");
        staleJob.setTriggeredAt(now.minus(10, ChronoUnit.MINUTES));
        staleJob.setCreatedAt(now.minus(10, ChronoUnit.MINUTES));
        repository.save(staleJob);

        // 未来工单:triggered_at 晚于阈值 → 不应被扫描到
        var freshJob = new DeploymentJobEntity();
        freshJob.setId(UUID.randomUUID());
        freshJob.setMapPackageId(fixtureB.packageId());
        freshJob.setMapSessionId(fixtureB.sessionId());
        freshJob.setStatus("DEPLOYING");
        freshJob.setTriggeredAt(now.plus(10, ChronoUnit.MINUTES));
        freshJob.setCreatedAt(now);
        repository.save(freshJob);

        var result = repository.findDeployingJobsOlderThan(staleThreshold);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo(staleJob.getId());
        assertThat(result.get(0).getStatus()).isEqualTo("DEPLOYING");
    }

    // ========== FK 链路建表辅助(复制自 FlywayMigrationTest,保持本仓库既有约定) ==========

    /** 建链辅助:同时返回 map_package_id 与关联的 map_session_id,供 deployment_job 测试用。 */
    private record DeploymentFixture(UUID packageId, UUID sessionId) {}

    /**
     * 造一条真实可用的 {@code map_package} 行,并一并返回其关联的 {@code map_session_id}。
     *
     * <p>复用 {@link #createValidMapPackageRow()} 建出完整 FK 链路,再沿
     * map_package → validation_run → map_revision → map_session 反查取得 session_id。
     */
    private DeploymentFixture createValidDeploymentFixture() {
        UUID packageId = createValidMapPackageRow();
        UUID sessionId = jdbcTemplate.queryForObject(
                """
                SELECT ms.id
                FROM map_package mp
                JOIN validation_run vr ON vr.id = mp.validation_run_id
                JOIN map_revision mr ON mr.id = vr.revision_id
                JOIN map_session ms ON ms.id = mr.session_id
                WHERE mp.id = ?
                """,
                (rs, n) -> rs.getObject("id", UUID.class),
                packageId);
        return new DeploymentFixture(packageId, sessionId);
    }

    /**
     * 造一条真实可用的 {@code map_package} 行(完整 FK 链路),供 deployment_job 测试使用。
     *
     * <p>各表 NOT NULL 列见 V1/V2/V4/V5 迁移文件。{@code map_package_id} 必须是
     * 有效外键,否则插入违规 deployment_job 行会先撞 FK 而非 CHECK,测不到约束本身。
     *
     * @return 新建 map_package 行的 id
     */
    private UUID createValidMapPackageRow() {
        UUID projectId = jdbcTemplate.queryForObject(
                """
                INSERT INTO map_project (site_id, robot_model, srid, origin_x, origin_y, origin_z)
                VALUES ('site-1', 'robot-x', 4326, 0, 0, 0) RETURNING id
                """,
                (rs, n) -> rs.getObject("id", UUID.class));
        // sha256 唯一约束(uq_point_cloud_asset_sha256):多个测试方法各调一次本方法,
        // 硬编码固定值会撞唯一键。用两个 UUID 拼成 64 hex,保证每次唯一。
        String assetSha256 = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        UUID assetId = jdbcTemplate.queryForObject(
                """
                INSERT INTO point_cloud_asset (sha256, raw_uri, srid, origin_x, origin_y, origin_z, captured_at)
                VALUES (?, 's3://raw/fixture.las', 4326, 0, 0, 0, now()) RETURNING id
                """,
                (rs, n) -> rs.getObject("id", UUID.class),
                assetSha256);
        UUID sessionId = jdbcTemplate.queryForObject(
                "INSERT INTO map_session (project_id) VALUES (?) RETURNING id",
                (rs, n) -> rs.getObject("id", UUID.class),
                projectId);
        UUID revisionId = jdbcTemplate.queryForObject(
                "INSERT INTO map_revision (session_id) VALUES (?) RETURNING id",
                (rs, n) -> rs.getObject("id", UUID.class),
                sessionId);
        UUID snapshotId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO revision_snapshot (id, revision_id, snapshot_hash, content)
                VALUES (?, ?, 'snap-hash-64-hex-placeholder-padding-to-64-chars-pad-pad-padd', '{}')
                """,
                snapshotId, revisionId);
        UUID validationRunId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO validation_run (id, revision_id, snapshot_id, rule_set_version, status)
                VALUES (?, ?, ?, '2026.1', 'PASSED')
                """,
                validationRunId, revisionId, snapshotId);
        UUID packageId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO map_package (id, validation_run_id, revision_id, point_cloud_asset_id,
                                         status, point_cloud_sha256, rule_set_version)
                VALUES (?, ?, ?, ?, 'READY',
                        'pkg-sha-64-hex-placeholder-padding-to-64-chars-pad-pad-padd-pad-pad',
                        '2026.1')
                """,
                packageId, validationRunId, revisionId, assetId);
        return packageId;
    }
}
