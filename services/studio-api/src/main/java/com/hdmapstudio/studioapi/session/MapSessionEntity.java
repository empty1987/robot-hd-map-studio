package com.hdmapstudio.studioapi.session;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_session 表的实体映射(M0 SessionModule)。
 *
 * <p>字段与 V1__init_schema.sql 中 map_session 表列名一一对应:
 * pointCloudAssetId 可空(会话刚创建时未绑定资产);status 默认 ASSET_INGESTED,
 * 由数据库 CHECK 约束保证取值合法。
 */
@Table("map_session")
public class MapSessionEntity {

    @Id private UUID id;
    private UUID projectId;
    private UUID pointCloudAssetId;
    private String status;
    private String createdBy;
    private Instant createdAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getProjectId() { return projectId; }
    public void setProjectId(UUID projectId) { this.projectId = projectId; }
    public UUID getPointCloudAssetId() { return pointCloudAssetId; }
    public void setPointCloudAssetId(UUID pointCloudAssetId) { this.pointCloudAssetId = pointCloudAssetId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
