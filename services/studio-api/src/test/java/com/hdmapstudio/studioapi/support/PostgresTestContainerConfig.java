package com.hdmapstudio.studioapi.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 测试专用 PostGIS 容器配置。
 *
 * <p>使用 postgis/postgis:16-3.4 镜像(PostgreSQL 16 + PostGIS 3.4),
 * 声明为 postgres 的兼容替代品,使 Testcontainers 的 PostgreSQLContainer
 * 能正确识别并启动。容器在静态块中启动一次,所有测试共享同一实例。
 */
public class PostgresTestContainerConfig
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgis/postgis:16-3.4")
                    .asCompatibleSubstituteFor("postgres"))
                    .withDatabaseName("hdmap_studio_test")
                    .withUsername("hdmap_test")
                    .withPassword("hdmap_test");

    static {
        POSTGRES.start();
    }

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        // 将容器的 JDBC 连接信息注入 Spring 环境,覆盖 application.yml 中的本地默认值
        TestPropertyValues.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword()
        ).applyTo(applicationContext.getEnvironment());
    }
}
