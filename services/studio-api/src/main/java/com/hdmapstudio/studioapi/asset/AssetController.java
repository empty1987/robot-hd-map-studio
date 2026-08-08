package com.hdmapstudio.studioapi.asset;

import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.RegisterPointCloudAssetRequest;
import com.hdmapstudio.studioapi.contracts.UpdateAssetManifestRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 点云资产登记 HTTP 端点(M0 AssetModule)。
 *
 * <p>POST /api/v1/gateway/assets —— 由 ROBOT_GATEWAY 或 SYSTEM_WORKER 角色调用,
 * 用于资产采集入库后登记点云资产(sha256 + 坐标基准)。资产是可追溯哈希链的入口,
 * 浏览器不得直接登记资产(发布权与资产写入均属服务端/网关侧)。
 *
 * <p>响应状态码:新建资产返回 201 CREATED,幂等重复登记(同 sha256 + 同坐标)
 * 也返回 201(createdAt 恒非空,不区分创建/复用,与蓝图"幂等提交不静默覆盖"一致)。
 */
@RestController
@RequestMapping("/api/v1/gateway")
public class AssetController {

    private final AssetService assetService;

    // 构造器注入:服务单例由 Spring 解析,字段保持 final
    public AssetController(AssetService assetService) {
        this.assetService = assetService;
    }

    /** 登记点云资产(幂等)。 */
    @PostMapping("/assets")
    @PreAuthorize("hasAnyRole('ROBOT_GATEWAY','SYSTEM_WORKER')")
    public ResponseEntity<PointCloudAsset> registerAsset(
            @Valid @RequestBody RegisterPointCloudAssetRequest request) {
        PointCloudAsset asset = assetService.registerAsset(request);
        // createdAt 恒非空;幂等重复请求也返回 201,不区分创建/复用
        HttpStatus status = asset.getCreatedAt() != null ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(asset);
    }

    /** 写回 manifest 存储位置(asset-worker 调用,仅 SYSTEM_WORKER 角色可执行)。 */
    @PatchMapping("/assets/{assetId}/manifest")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public PointCloudAsset updateManifest(
            @PathVariable UUID assetId,
            @Valid @RequestBody UpdateAssetManifestRequest request) {
        return assetService.updateManifestUri(assetId, request.getManifestUri());
    }
}
