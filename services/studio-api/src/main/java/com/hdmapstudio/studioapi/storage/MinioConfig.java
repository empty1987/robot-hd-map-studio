package com.hdmapstudio.studioapi.storage;

import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MinIO 客户端配置(M0-3 ManifestModule)。
 *
 * <p>声明两个 {@link MinioClient} bean,分别指向不同端点:
 * <ul>
 *   <li>{@link #INTERNAL}:studio-api 进程自己读写对象(如读取 manifest.json)所用,
 *       必须使用容器间可达的地址(如 docker-compose 内的 {@code minio} 服务名)。</li>
 *   <li>{@link #PRESIGN}:只用于生成预签名 URL 字符串。预签名是本地 HMAC 签名运算,
 *       不需要真的连接到这个端点,因此可以配置成浏览器可达的公网/宿主机映射地址,
 *       即使 studio-api 容器内网络不可达也没关系。</li>
 * </ul>
 */
@Configuration
public class MinioConfig {

    public static final String INTERNAL = "minioInternalClient";
    public static final String PRESIGN = "minioPresignClient";

    @Bean(INTERNAL)
    public MinioClient minioInternalClient(
            @Value("${minio.endpoint}") String endpoint,
            @Value("${minio.access-key}") String accessKey,
            @Value("${minio.secret-key}") String secretKey) {
        return MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
    }

    @Bean(PRESIGN)
    public MinioClient minioPresignClient(
            @Value("${minio.public-endpoint}") String publicEndpoint,
            @Value("${minio.access-key}") String accessKey,
            @Value("${minio.secret-key}") String secretKey) {
        return MinioClient.builder()
                .endpoint(publicEndpoint)
                .credentials(accessKey, secretKey)
                .build();
    }
}
