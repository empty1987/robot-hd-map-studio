package com.hdmapstudio.studioapi.asset;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

/**
 * point_cloud_asset 表的数据访问接口(Spring Data JDBC)。
 *
 * <p>除基础 CRUD 外,提供 {@link #findBySha256(String)} 用于幂等登记:
 * 同一 sha256 的资产只允许登记一次,后续登记走坐标一致性校验。
 */
public interface PointCloudAssetRepository extends CrudRepository<PointCloudAssetEntity, UUID> {
    Optional<PointCloudAssetEntity> findBySha256(String sha256);
}
