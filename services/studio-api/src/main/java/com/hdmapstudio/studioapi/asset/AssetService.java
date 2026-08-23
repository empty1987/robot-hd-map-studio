package com.hdmapstudio.studioapi.asset;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateOrigin;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.RegisterPointCloudAssetRequest;
import com.hdmapstudio.studioapi.session.SessionService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 点云资产幂等登记服务(M0 AssetModule 核心逻辑)。
 *
 * <p>职责:
 * <ul>
 *   <li>校验请求完整性(坐标系/原点/必填字段);</li>
 *   <li>通过 SessionService 校验 sessionId 存在性(单入口,不直接持有 MapSessionRepository);</li>
 *   <li>按 sha256 查找已有资产:若存在且坐标一致 → 幂等返回同一 asset id 并绑定会话;</li>
 *   <li>若同 sha256 但坐标不一致 → 抛 ASSET_HASH_MISMATCH(可追溯哈希链不允许同一哈希对应不同坐标基准);</li>
 *   <li>若不存在 → 新建资产实体并绑定会话。</li>
 * </ul>
 *
 * <p>核心不变量:点云是只读、不可变资产,sha256 + 坐标基准构成可追溯哈希链的入口。
 * 任何草稿、语义对象、地图包都必须绑定此 assetId,因此登记的幂等性与一致性至关重要。
 */
@Service
public class AssetService {

    private final PointCloudAssetRepository assetRepository;
    private final SessionService sessionService;

    // 构造器注入:Repository 与 SessionService 由 Spring 解析,字段保持 final
    public AssetService(
            PointCloudAssetRepository assetRepository, SessionService sessionService) {
        this.assetRepository = assetRepository;
        this.sessionService = sessionService;
    }

    /**
     * 登记点云资产(幂等)。
     *
     * <p>幂等语义:同一 sha256 + 同一坐标基准 → 返回同一 asset id,不重复创建。
     * 同一 sha256 + 不同坐标基准 → 拒绝(ASSET_HASH_MISMATCH),因为哈希链要求
     * sha256 与坐标基准一一对应。
     *
     * @param request 含 sessionId/sha256/rawUri/srid/origin/capturedAt 的登记请求
     * @return contracts PointCloudAsset 模型(含服务端生成的 id 与 createdAt)
     */
    public PointCloudAsset registerAsset(RegisterPointCloudAssetRequest request) {
        validateCompleteness(request);

        // 通过 SessionService 校验 sessionId 存在性(单入口,避免 AssetService 直接持有 MapSessionRepository)
        sessionService.getSessionOrThrow(request.getSessionId());

        var existing = assetRepository.findBySha256(request.getSha256());
        if (existing.isPresent()) {
            PointCloudAssetEntity found = existing.get();
            if (!coordinatesMatch(found, request)) {
                throw new ApiException(
                        ErrorCode.ASSET_HASH_MISMATCH, HttpStatus.BAD_REQUEST,
                        "同一 sha256 已登记但坐标系/原点不一致: " + request.getSha256());
            }
            // 幂等绑定:同 sha256 + 同坐标 → 返回同一 asset id,并把会话的 pointCloudAssetId 指向它
            sessionService.bindPointCloudAsset(request.getSessionId(), found.getId());
            return toApiModel(found);
        }

        PointCloudAssetEntity entity = new PointCloudAssetEntity();
        entity.setSha256(request.getSha256());
        entity.setRawUri(request.getRawUri());
        entity.setSrid(request.getSrid());
        // CoordinateOrigin.x/y/z 是 BigDecimal(openapi type:number → BigDecimal),
        // 实体用 double 存储,在此做精度转换
        entity.setOriginX(request.getOrigin().getX().doubleValue());
        entity.setOriginY(request.getOrigin().getY().doubleValue());
        entity.setOriginZ(request.getOrigin().getZ().doubleValue());
        entity.setCapturedAt(request.getCapturedAt().toInstant());
        entity.setCreatedAt(Instant.now());
        PointCloudAssetEntity saved = assetRepository.save(entity);

        sessionService.bindPointCloudAsset(request.getSessionId(), saved.getId());
        return toApiModel(saved);
    }

    /**
     * 校验请求完整性:坐标系/原点缺失抛 ASSET_COORDINATE_ORIGIN_MISSING,
     * 其他必填字段缺失抛 ASSET_INCOMPLETE。
     */
    private void validateCompleteness(RegisterPointCloudAssetRequest request) {
        if (request.getOrigin() == null || request.getSrid() == null || request.getSrid() == 0) {
            throw new ApiException(
                    ErrorCode.ASSET_COORDINATE_ORIGIN_MISSING, HttpStatus.BAD_REQUEST,
                    "坐标系或原点缺失");
        }
        if (isBlank(request.getRawUri()) || isBlank(request.getSha256())
                || request.getCapturedAt() == null || request.getSessionId() == null) {
            throw new ApiException(
                    ErrorCode.ASSET_INCOMPLETE, HttpStatus.BAD_REQUEST,
                    "点云资产必填字段缺失(rawUri/sha256/capturedAt/sessionId)");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 比较已有资产与请求的坐标基准是否一致。
     *
     * <p>实体 originX/Y/Z 是 double(写入时由 BigDecimal.doubleValue() 截断),
     * 请求 origin.x/y/z 是 BigDecimal。直接比较 double:同一 BigDecimal 两次
     * 调用 doubleValue() 的截断是确定性的,bit 级相等。这避免了
     * BigDecimal.valueOf(storedDouble).compareTo(originalBigDecimal) 对高精度
     * 输入(超过 15-16 位有效数字)返回非零、从而把幂等重注册误报为
     * ASSET_HASH_MISMATCH 冲突的 bug。
     */
    private boolean coordinatesMatch(
            PointCloudAssetEntity existing, RegisterPointCloudAssetRequest request) {
        return existing.getSrid() == request.getSrid()
                && existing.getOriginX() == request.getOrigin().getX().doubleValue()
                && existing.getOriginY() == request.getOrigin().getY().doubleValue()
                && existing.getOriginZ() == request.getOrigin().getZ().doubleValue();
    }

    /**
     * 写回点云资产的 manifest 存储位置(asset-worker 调用)。
     *
     * <p>不存在时抛 ASSET_NOT_FOUND;存在时覆盖写入 manifestUri 并保存。
     *
     * @param assetId 目标点云资产 ID
     * @param manifestUri asset-worker 生成的 manifest.json 存储位置(如 s3://bucket/key)
     * @return contracts PointCloudAsset 模型(含更新后的 manifestUri)
     */
    public PointCloudAsset updateManifestUri(UUID assetId, String manifestUri) {
        PointCloudAssetEntity entity = findByIdOrThrow(assetId);
        entity.setManifestUri(manifestUri);
        return toApiModel(assetRepository.save(entity));
    }

    /** 按 ID 读取点云资产实体,不存在抛 ASSET_NOT_FOUND。 */
    PointCloudAssetEntity findByIdOrThrow(UUID assetId) {
        return assetRepository.findById(assetId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.ASSET_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "点云资产不存在: " + assetId));
    }

    /**
     * 按 ID 读取点云资产(契约模型)。
     *
     * <p>与包级可见的 {@link #findByIdOrThrow(UUID)} 的区别:那个返回实体、供本包内部
     * 使用;这个返回契约模型、供跨包调用方(M2 ValidationModule 冻结快照时需要
     * sha256 与坐标基准)使用,避免调用方直连 repository 绕过 Service 单入口约定。
     */
    public PointCloudAsset getAssetOrThrow(UUID assetId) {
        return toApiModel(findByIdOrThrow(assetId));
    }

    /** 实体 → contracts PointCloudAsset 模型。时间从 Instant 转 OffsetDateTime(UTC)。 */
    private PointCloudAsset toApiModel(PointCloudAssetEntity entity) {
        PointCloudAsset model = new PointCloudAsset();
        model.setId(entity.getId());
        model.setSha256(entity.getSha256());
        model.setRawUri(entity.getRawUri());
        model.setManifestUri(entity.getManifestUri());
        model.setSrid(entity.getSrid());
        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(entity.getSrid());
        // 实体 double → contracts BigDecimal,保持数值一致
        origin.setX(BigDecimal.valueOf(entity.getOriginX()));
        origin.setY(BigDecimal.valueOf(entity.getOriginY()));
        origin.setZ(BigDecimal.valueOf(entity.getOriginZ()));
        model.setOrigin(origin);
        model.setCapturedAt(entity.getCapturedAt().atOffset(ZoneOffset.UTC));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
}
