package com.hdmapstudio.releaseagent.config;

import io.minio.MinioClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * release-agent 基础设施配置(M3-B Task 9)。
 *
 * <p>注入式 RestClient(对齐 studio-api MapWorkerConfig 模式,Spring Boot 3.3.4 API):
 * 用于 ReceiptReporter 回调 studio-api。MinioClient 用于拉取 .osm 文件做哈希校验与安装。
 */
@Configuration
public class ReleaseAgentConfig {

    @Bean
    public RestClient studioApiRestClient(
            @Value("${hdmap.studio-api.base-url:http://studio-api:8080}") String baseUrl,
            @Value("${hdmap.studio-api.timeout-ms:10000}") long timeoutMs) {
        ClientHttpRequestFactory factory = ClientHttpRequestFactories.get(
                ClientHttpRequestFactorySettings.DEFAULTS
                        .withConnectTimeout(Duration.ofMillis(timeoutMs))
                        .withReadTimeout(Duration.ofMillis(timeoutMs)));
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Bean
    public MinioClient minioClient(
            @Value("${minio.endpoint:http://minio:9000}") String endpoint,
            @Value("${minio.access-key:hdmap_minio}") String accessKey,
            @Value("${minio.secret-key:hdmap_minio_dev_password}") String secretKey) {
        // 显式配 region(与 studio-api MinioConfig 一致):minio-java SDK 未配 region 时
        // 会为自动探测 bucket region 发起 HeadBucket 网络请求,显式传入可跳过该探测。
        return MinioClient.builder()
                .endpoint(endpoint)
                .region("us-east-1")
                .credentials(accessKey, secretKey)
                .build();
    }
}
