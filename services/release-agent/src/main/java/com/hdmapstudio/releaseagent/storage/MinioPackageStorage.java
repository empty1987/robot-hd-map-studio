package com.hdmapstudio.releaseagent.storage;

import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import java.io.ByteArrayOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * MinIO 实现的 .osm 文件拉取(M3-B Task 9)。
 *
 * <p>复用 studio-api 的 MinIO 配置风格(endpoint/access-key/secret-key/bucket)。
 * studio-api 侧构建产物 .osm 由 lanelet2-builder 写入 MinIO,release-agent 按 osmObjectKey 拉取。
 */
@Component
public class MinioPackageStorage implements PackageStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioPackageStorage.class);

    private final MinioClient minioClient;
    private final String bucket;

    public MinioPackageStorage(
            MinioClient minioClient,
            @Value("${minio.bucket:hdmap-point-cloud}") String bucket) {
        this.minioClient = minioClient;
        this.bucket = bucket;
    }

    @Override
    public byte[] fetch(String osmObjectKey) {
        try (var response = minioClient.getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(osmObjectKey)
                .build());
             var out = new ByteArrayOutputStream()) {
            response.transferTo(out);
            return out.toByteArray();
        } catch (Exception e) {
            log.error("拉取 osm 文件失败 osmObjectKey={}", osmObjectKey, e);
            throw new RuntimeException("拉取 osm 文件失败: " + osmObjectKey, e);
        }
    }
}
