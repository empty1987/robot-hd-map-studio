package com.hdmapstudio.studioapi.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ChunkManifest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.session.MapSessionRepository;
import com.hdmapstudio.studioapi.storage.MinioConfig;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.http.Method;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 点云分块 manifest 只读端点(M0-3 ManifestModule)。
 *
 * <p>GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest —— 是 M0-4
 * 前端 point-cloud-runtime 拉取分块数据的唯一入口。核心职责:
 * <ul>
 *   <li>校验会话存在且已绑定点云资产,资产已完成 manifest 生成
 *       (未就绪时抛 MANIFEST_NOT_READY,409);</li>
 *   <li>通过内部 MinIO 客户端读取 manifest.json 原文;</li>
 *   <li>把每个 chunk 的 uri 重写为短时预签名 URL(用公网可达的预签名客户端签名),
 *       浏览器凭此 URL 直接拉取点云分块,不经过 studio-api 转发。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/map-sessions")
public class ManifestController {

    private final MapSessionRepository sessionRepository;
    private final PointCloudAssetRepository assetRepository;
    private final MinioClient internalMinioClient;
    private final MinioClient presignMinioClient;
    private final ObjectMapper objectMapper;
    private final String bucket;
    private final int presignedTtlMinutes;

    public ManifestController(
            MapSessionRepository sessionRepository,
            PointCloudAssetRepository assetRepository,
            @Qualifier(MinioConfig.INTERNAL) MinioClient internalMinioClient,
            @Qualifier(MinioConfig.PRESIGN) MinioClient presignMinioClient,
            ObjectMapper objectMapper,
            @Value("${minio.bucket}") String bucket,
            @Value("${minio.presigned-url-ttl-minutes}") int presignedTtlMinutes) {
        this.sessionRepository = sessionRepository;
        this.assetRepository = assetRepository;
        this.internalMinioClient = internalMinioClient;
        this.presignMinioClient = presignMinioClient;
        this.objectMapper = objectMapper;
        this.bucket = bucket;
        this.presignedTtlMinutes = presignedTtlMinutes;
    }

    @GetMapping("/{sessionId}/point-cloud/manifest")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ChunkManifest getManifest(@PathVariable UUID sessionId) throws Exception {
        var session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SESSION_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "会话不存在: " + sessionId));
        if (session.getPointCloudAssetId() == null) {
            throw new ApiException(
                    ErrorCode.MANIFEST_NOT_READY, HttpStatus.CONFLICT, "会话尚未绑定点云资产");
        }
        var asset = assetRepository.findById(session.getPointCloudAssetId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.ASSET_NOT_FOUND, HttpStatus.NOT_FOUND, "点云资产不存在"));
        if (asset.getManifestUri() == null) {
            throw new ApiException(
                    ErrorCode.MANIFEST_NOT_READY, HttpStatus.CONFLICT, "manifest 尚未生成");
        }

        String manifestKey = objectKeyFromUri(asset.getManifestUri());
        byte[] manifestBytes;
        try (var stream = internalMinioClient.getObject(
                GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
            manifestBytes = stream.readAllBytes();
        }
        ChunkManifest manifest = objectMapper.readValue(manifestBytes, ChunkManifest.class);

        for (var chunk : manifest.getChunks()) {
            String chunkKey = objectKeyFromUri(chunk.getUri());
            String presigned = presignMinioClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(bucket)
                            .object(chunkKey)
                            .expiry(presignedTtlMinutes, TimeUnit.MINUTES)
                            .build());
            chunk.setUri(presigned);
        }
        return manifest;
    }

    /** 约定:asset-worker 写入的 URI 形如 s3://{bucket}/{key},这里只取 key 部分。 */
    private String objectKeyFromUri(String uri) {
        URI parsed = URI.create(uri);
        String path = parsed.getPath();
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
