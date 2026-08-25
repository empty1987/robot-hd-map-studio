package com.hdmapstudio.studioapi.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.storage.MinioConfig;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 从 MinIO 读取 manifest.json 并反序列化(M2-2 抽取)。
 *
 * <p>原 ManifestController 内联读 MinIO 的逻辑抽出至此,供 manifest 端点
 * 与校验路径(Task 10 取包围盒)复用。本类<b>不做 URI 预签名</b>——
 * 预签名是 API 响应的展示职责,留在 ManifestController。
 *
 * <p>读取失败(MinIO 不可达/对象缺失/解析失败/URI 畸形)统一映射为
 * {@code ApiException(INTERNAL_ERROR, 500)};调用方据语义处理
 * (manifest 端点 → 500;校验路径 → 视为 FAILED,见 Task 10)。
 */
@Service
public class ManifestService {

    private static final Logger log = LoggerFactory.getLogger(ManifestService.class);

    private final MinioClient minioClient;
    private final String bucket;
    private final ObjectMapper objectMapper;

    // 修正 brief 疏漏:容器中有两个 MinioClient bean(internal + presign),
    // 无 qualifier 会 NoUniqueBeanDefinitionException,必须用 @Qualifier(INTERNAL)。
    public ManifestService(
            @Qualifier(MinioConfig.INTERNAL) MinioClient minioClient,
            @Value("${minio.bucket}") String bucket,
            ObjectMapper objectMapper) {
        this.minioClient = minioClient;
        this.bucket = bucket;
        this.objectMapper = objectMapper;
    }

    /** 读取并反序列化 manifest。manifestUri 形如 {@code s3://{bucket}/{key}}。 */
    public PointCloudManifest readManifest(String manifestUri) {
        try {
            String manifestKey = objectKeyFromUri(manifestUri);
            byte[] manifestBytes;
            try (var stream = minioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
                manifestBytes = stream.readAllBytes();
            }
            return objectMapper.readValue(manifestBytes, PointCloudManifest.class);
        } catch (io.minio.errors.MinioException | GeneralSecurityException
                | IOException | IllegalArgumentException | NullPointerException e) {
            // 统一映射为 INTERNAL_ERROR:异常详情(bucket/key/endpoint)只记日志,不透传客户端
            log.error("读取 manifest 失败 uri={}", manifestUri, e);
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "读取 manifest 失败");
        }
    }

    /** 约定:asset-worker 写入的 URI 形如 s3://{bucket}/{key},这里只取 key 部分。 */
    private String objectKeyFromUri(String uri) {
        String path;
        try {
            path = new java.net.URI(uri).getPath();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("manifest URI 畸形: " + uri, e);
        }
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("manifest URI 无路径: " + uri);
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
