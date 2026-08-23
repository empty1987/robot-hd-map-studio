package com.hdmapstudio.studioapi.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 测试专用 MinIO 容器配置(M0-6:ManifestController 成功路径集成测试)。
 *
 * <p>与生产/本地开发不同,测试环境里"内部端点"和"公网端点"没有实际区别——
 * JVM 测试进程和 Testcontainers 容器都跑在同一台宿主机上,两个 MinioClient
 * bean 都指向同一个 Testcontainers 映射端口,与 {@link PostgresTestContainerConfig}
 * 同样的单例容器模式:静态块中启动一次,所有测试共享。
 */
public class MinioTestContainerConfig
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    public static final MinIOContainer MINIO =
            new MinIOContainer(DockerImageName.parse("minio/minio:RELEASE.2024-08-29T01-40-52Z"))
                    .withUserName("hdmap_minio_test")
                    .withPassword("hdmap_minio_test_password");

    static {
        MINIO.start();
    }

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        TestPropertyValues.of(
                "minio.endpoint=" + MINIO.getS3URL(),
                "minio.public-endpoint=" + MINIO.getS3URL(),
                "minio.access-key=" + MINIO.getUserName(),
                "minio.secret-key=" + MINIO.getPassword(),
                "minio.bucket=hdmap-point-cloud-test"
        ).applyTo(applicationContext.getEnvironment());
    }
}
