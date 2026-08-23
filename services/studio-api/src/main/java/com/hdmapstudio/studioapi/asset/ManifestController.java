package com.hdmapstudio.studioapi.asset;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.session.MapSessionRepository;
import com.hdmapstudio.studioapi.storage.MinioConfig;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.errors.MinioException;
import io.minio.http.Method;
import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 点云流式 manifest 只读端点(M0-6 ManifestModule)。
 *
 * <p>GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest —— 前端
 * point-cloud-runtime 拉取流式八叉树 manifest 的唯一入口。核心职责:
 * <ul>
 *   <li>校验会话存在且已绑定点云资产,资产已完成 manifest 生成
 *       (未就绪时抛 MANIFEST_NOT_READY,409);</li>
 *   <li>通过 {@link ManifestService} 读取 manifest.json 原文(M2-2 抽取,供
 *       manifest 端点与校验路径复用);</li>
 *   <li>对 PotreeConverter 产出的 3 个固定对象(metadata.json/octree.bin/hierarchy.bin)
 *       分别签发短时预签名 URL(用公网可达的预签名客户端签名),浏览器凭此 URL 用
 *       {@code loading2} 加载器直接流式拉取八叉树节点,不经过 studio-api 转发,
 *       也不开放 MinIO 桶的公共读权限。点数不超过全量加载阈值时(见 asset-worker
 *       processAsset.ts 的 FULL_LOAD_MAX_POINTS),manifest 还会带上
 *       {@code rawPointsUri}(原始点云直接预签名),前端整体加载渲染,跳过八叉树
 *       流式 LOD——同样的预签名规则也适用于这个字段。</li>
 * </ul>
 *
 * <p>MinIO/网络失败(对象不存在、连接不可达、凭证错误等)统一捕获并映射为
 * {@link ErrorCode#INTERNAL_ERROR} + 500,保证响应体始终是契约里的 {@code ApiError}
 * 形状(带 code/traceId),不会因为异常直接穿透到 Spring Boot 默认错误页而破坏
 * 全仓库统一的错误处理约定与 traceId 可追溯性要求。manifest 读取失败由
 * {@link ManifestService} 映射为 ApiException;预签名失败由本 Controller 映射。
 */
@RestController
@RequestMapping("/api/v1/map-sessions")
public class ManifestController {

    private static final Logger log = LoggerFactory.getLogger(ManifestController.class);

    private final MapSessionRepository sessionRepository;
    private final PointCloudAssetRepository assetRepository;
    private final ManifestService manifestService;
    private final MinioClient presignMinioClient;
    private final String bucket;
    private final int presignedTtlMinutes;

    public ManifestController(
            MapSessionRepository sessionRepository,
            PointCloudAssetRepository assetRepository,
            ManifestService manifestService,
            @Qualifier(MinioConfig.PRESIGN) MinioClient presignMinioClient,
            @Value("${minio.bucket}") String bucket,
            @Value("${minio.presigned-url-ttl-minutes}") int presignedTtlMinutes) {
        this.sessionRepository = sessionRepository;
        this.assetRepository = assetRepository;
        this.manifestService = manifestService;
        this.presignMinioClient = presignMinioClient;
        this.bucket = bucket;
        this.presignedTtlMinutes = presignedTtlMinutes;
    }

    @GetMapping("/{sessionId}/point-cloud/manifest")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public PointCloudManifest getManifest(@PathVariable UUID sessionId) {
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

        try {
            // manifest 读取委托给 ManifestService(M2-2 抽取),失败统一映射为
            // ApiException(INTERNAL_ERROR) 由 ManifestService 抛出,这里重新抛出。
            PointCloudManifest manifest = manifestService.readManifest(asset.getManifestUri());

            var potree = manifest.getPotree();
            potree.setMetadataUri(presignedUrl(potree.getMetadataUri()));
            potree.setOctreeUri(presignedUrl(potree.getOctreeUri()));
            potree.setHierarchyUri(presignedUrl(potree.getHierarchyUri()));
            if (manifest.getRawPointsUri() != null) {
                manifest.setRawPointsUri(presignedUrl(manifest.getRawPointsUri()));
            }
            return manifest;
        } catch (ApiException e) {
            // ManifestService 已映射为 INTERNAL_ERROR,重新抛出保持 500 行为
            throw e;
        } catch (MinioException | GeneralSecurityException | IOException
                | IllegalArgumentException e) {
            // 预签名失败(MinIO 不可达/对象缺失/URI 畸形)映射为 INTERNAL_ERROR + 500,
            // 保持原 ManifestController 的错误处理行为与 ApiError 响应形状。
            log.error("预签名 manifest URL 失败 sessionId={}", sessionId, e);
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "预签名 URL 失败");
        }
    }

    /** 约定:asset-worker 写入的 URI 形如 s3://{bucket}/{key},这里只取 key 部分。 */
    private String objectKeyFromUri(String uri) {
        URI parsed = URI.create(uri);
        String path = parsed.getPath();
        return path.startsWith("/") ? path.substring(1) : path;
    }

    /** 把 manifest.json 里的 s3:// 内部 URI 换成短时预签名 URL,供浏览器直连访问。 */
    private String presignedUrl(String internalUri) throws MinioException,
            GeneralSecurityException, IOException {
        return presignMinioClient.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                        .method(Method.GET)
                        .bucket(bucket)
                        .object(objectKeyFromUri(internalUri))
                        .expiry(presignedTtlMinutes, TimeUnit.MINUTES)
                        .build());
    }
}
