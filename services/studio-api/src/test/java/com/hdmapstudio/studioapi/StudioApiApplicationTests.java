package com.hdmapstudio.studioapi;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;

// Task 1 引入 Flyway + 数据源依赖后,Spring 启动时会尝试连接数据源执行迁移,
// 本测试必须挂上 Testcontainers PostGIS 容器才能加载上下文。
// PostgresTestContainerConfig 的容器是静态单例,与 FlywayMigrationTest 共享同一实例。
@SpringBootTest
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class StudioApiApplicationTests {

    @Test
    void contextLoads() {
    }
}
