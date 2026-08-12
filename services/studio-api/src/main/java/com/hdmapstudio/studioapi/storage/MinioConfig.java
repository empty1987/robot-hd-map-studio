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
 *   <li>{@link #PRESIGN}:只用于生成预签名 URL 字符串,配置成浏览器可达的公网/宿主机
 *       映射地址,即使 studio-api 容器内网络无法连通这个地址也应当能正常工作。</li>
 * </ul>
 *
 * <p><b>两个 bean 都显式指定 {@code region}:</b> minio-java SDK 的
 * {@code getPresignedObjectUrl} 在客户端未配置 region 时,会为了自动探测 bucket
 * 所在 region 而发起一次真实的 HeadBucket 网络请求——这与"预签名是纯本地 HMAC
 * 签名运算,不需要网络连通"的直觉相反(M0-3 阶段的注释曾这样假设,但从未在真实
 * 容器网络拓扑下验证过:M0-5 端到端联调首次实际调用该端点时,{@link #PRESIGN}
 * 客户端因为在 studio-api 容器内无法连通宿主机地址而在这次隐式探测请求上抛出
 * {@code ConnectException},暴露了这个问题)。显式传入 region 能让 SDK 跳过该
 * 探测请求,签名过程才真正是纯本地计算,不要求容器网络连通到 PRESIGN 端点。
 * 与 Node 侧(asset-worker、scripts)的 {@code @aws-sdk/client-s3} 统一使用
 * {@code region: "us-east-1"} 保持一致。
 */
@Configuration
public class MinioConfig {

    public static final String INTERNAL = "minioInternalClient";
    public static final String PRESIGN = "minioPresignClient";

    /** 与 Node 侧 S3Client 保持一致的占位 region;MinIO 不做真正的多 region 校验。 */
    private static final String REGION = "us-east-1";

    @Bean(INTERNAL)
    public MinioClient minioInternalClient(
            @Value("${minio.endpoint}") String endpoint,
            @Value("${minio.access-key}") String accessKey,
            @Value("${minio.secret-key}") String secretKey) {
        return MinioClient.builder()
                .endpoint(endpoint)
                .region(REGION)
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
                .region(REGION)
                .credentials(accessKey, secretKey)
                .build();
    }
}
