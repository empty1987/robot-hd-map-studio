package com.hdmapstudio.studioapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;

/**
 * Flyway 迁移验证测试。
 *
 * <p>通过 Testcontainers 启动 PostGIS 容器,Spring Boot 启动时自动执行
 * classpath:db/migration 下的 Flyway 迁移脚本,本测试断言迁移完成后
 * 各里程碑创建的表确实存在。
 */
@SpringBootTest
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class FlywayMigrationTest {

    @Autowired
    private DataSource dataSource;

    // JdbcTemplate 由 Spring Boot 基于 DataSource 自动配置;CHECK 约束测试用它造 FK 链路更简洁。
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void expectedTablesExistAfterMigration() throws Exception {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var resultSet = statement.executeQuery(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")) {
            var tableNames = new java.util.HashSet<String>();
            while (resultSet.next()) {
                tableNames.add(resultSet.getString("table_name"));
            }
            assertThat(tableNames)
                    .contains(
                            "map_project",
                            "map_session",
                            "point_cloud_asset",
                            "map_revision",
                            "edit_operation",
                            "semantic_feature",
                            "feature_relation",
                            // V6(M3-A):审批决议追加式日志表
                            "map_approval");
        }
    }

    /**
     * V4 迁移断言:revision_snapshot / validation_run / validation_issue 三张表存在。
     *
     * <p>map_package 表由 M2-6 的 V5 迁移创建,不属本断言范围;
     * 早期(M2-1)用 {@code doesNotContain("map_package")} 做的护栏随 V5 落地已失效,已移除。
     */
    @Test
    void v4CreatesValidationTables() throws Exception {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var resultSet = statement.executeQuery(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")) {
            var tableNames = new java.util.HashSet<String>();
            while (resultSet.next()) {
                tableNames.add(resultSet.getString("table_name"));
            }
            assertThat(tableNames)
                    .contains("revision_snapshot", "validation_run", "validation_issue");
        }
    }

    /**
     * V6 迁移断言:map_approval 的 CHECK 约束 {@code ck_map_approval_decision} 真的生效。
     *
     * <p>CHECK 约束锁死 APPROVED/REJECTED 各自的 NULL 语义:REJECTED 不得带签名,
     * APPROVED 不得缺签名。约束写错(例如拼错列名、逻辑写反)不会有任何其他测试发现——
     * PostgreSQL 对语法正确但语义错误的 CHECK 不会报错,只能靠行为测试捕获。
     *
     * <p>brief Step 5 的注意指出:测试 INSERT 若用 {@code gen_random_uuid()} 填
     * {@code map_package_id} 会先撞外键约束而非 CHECK 约束,测不到 CHECK 本身。
     * 故此处先按 V1→V5 迁移的 NOT NULL 列链路造一条真实 {@code map_package} 行
     * (map_project → point_cloud_asset → map_session → map_revision →
     * revision_snapshot → validation_run → map_package),拿到可用 map_package_id
     * 后再插入违规的 map_approval 行,确保撞的是 CHECK 而非 FK。
     *
     * <p>两个 OR 分支对称覆盖:REJECTED 带签名 / APPROVED 缺签名——任一分支
     * 被写反(例如漏掉 {@code reason IS NULL})都应被本测试捕获。
     */
    @Test
    void mapApprovalCheckConstraintRejectsInvalidRows() {
        UUID packageId = createValidMapPackageRow();

        // REJECTED 却带签名 —— CHECK 必须拒绝
        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                INSERT INTO map_approval
                  (id, map_package_id, decision, decided_by, decided_at,
                   reason, manifest_json, signature, signing_key_id)
                VALUES (gen_random_uuid(), ?, 'REJECTED', 'u', now(),
                        '理由', '{}', 'sig', 'k')
                """,
                packageId))
                // 收窄为 DataIntegrityViolationException:区别于连接/锁/超时等偶发 DB 错误,
                // 确认是约束违约(FK 已造为有效值,失败只能来自 CHECK)
                .isInstanceOf(DataIntegrityViolationException.class);

        // APPROVED 却缺签名(manifest_json 为 NULL)—— CHECK 必须拒绝
        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                INSERT INTO map_approval
                  (id, map_package_id, decision, decided_by, decided_at, reason)
                VALUES (gen_random_uuid(), ?, 'APPROVED', 'u', now(), NULL)
                """,
                packageId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * 造一条真实可用的 {@code map_package} 行(完整 FK 链路),供 CHECK 约束测试使用。
     *
     * <p>各表 NOT NULL 列见 V1/V2/V4/V5 迁移文件。{@code map_package_id} 必须是
     * 有效外键,否则插入违规 map_approval 行会先撞 FK 而非 CHECK,测不到约束本身。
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
        UUID assetId = jdbcTemplate.queryForObject(
                """
                INSERT INTO point_cloud_asset (sha256, raw_uri, srid, origin_x, origin_y, origin_z, captured_at)
                VALUES ('a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e3f4a5b6c7d8e9f0a1b2',
                        's3://raw/fixture.las', 4326, 0, 0, 0, now()) RETURNING id
                """,
                (rs, n) -> rs.getObject("id", UUID.class));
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
