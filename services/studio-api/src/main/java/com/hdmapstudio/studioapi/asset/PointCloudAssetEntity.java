package com.hdmapstudio.studioapi.asset;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * point_cloud_asset 表的实体映射(M0 AssetModule)。
 *
 * <p>字段与 V1__init_schema.sql 中 point_cloud_asset 表列名一一对应
 * (Spring Data JDBC 默认 camelCase ↔ snake_case 映射):
 * <ul>
 *   <li>{@code id} 由数据库 gen_random_uuid() 默认生成;</li>
 *   <li>{@code sha256} 为 64 字符十六进制,UNIQUE 约束由 DDL 保证;</li>
 *   <li>{@code manifestUri} 可空(asset-worker 生成 manifest 后回写,不在本计划范围);</li>
 *   <li>{@code capturedAt / createdAt} 使用 Instant,数据库列为 TIMESTAMPTZ。</li>
 * </ul>
 *
 * <p>字段保持可变 + setter 是 Spring Data JDBC 实例化与写入的需要,
 * 与 Task 1-3 的实体风格一致(不可变 record 会绕过默认构造路径)。
 */
@Table("point_cloud_asset")
public class PointCloudAssetEntity {

    @Id private UUID id;
    private String sha256;
    private String rawUri;
    private String manifestUri;
    private int srid;
    private double originX;
    private double originY;
    private double originZ;
    private Instant capturedAt;
    private Instant createdAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public String getRawUri() { return rawUri; }
    public void setRawUri(String rawUri) { this.rawUri = rawUri; }
    public String getManifestUri() { return manifestUri; }
    public void setManifestUri(String manifestUri) { this.manifestUri = manifestUri; }
    public int getSrid() { return srid; }
    public void setSrid(int srid) { this.srid = srid; }
    public double getOriginX() { return originX; }
    public void setOriginX(double originX) { this.originX = originX; }
    public double getOriginY() { return originY; }
    public void setOriginY(double originY) { this.originY = originY; }
    public double getOriginZ() { return originZ; }
    public void setOriginZ(double originZ) { this.originZ = originZ; }
    public Instant getCapturedAt() { return capturedAt; }
    public void setCapturedAt(Instant capturedAt) { this.capturedAt = capturedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
