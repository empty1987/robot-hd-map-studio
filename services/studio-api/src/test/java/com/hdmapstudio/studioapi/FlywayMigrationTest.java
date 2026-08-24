package com.hdmapstudio.studioapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
                            "feature_relation");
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
}
