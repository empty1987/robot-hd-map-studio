package com.hdmapstudio.studioapi.session;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_project 表的实体映射(M0 SessionModule)。
 *
 * <p>字段与 V1__init_schema.sql 中 map_project 表列名一一对应( snake_case ),
 * 由 Spring Data JDBC 自动映射。字段保持可变 + setter 是出于
 * Spring Data JDBC 实例化与写入的需要,不可变 record 会绕过默认构造路径。
 */
@Table("map_project")
public class MapProjectEntity {

    @Id private UUID id;
    private String siteId;
    private String robotModel;
    private int srid;
    private double originX;
    private double originY;
    private double originZ;
    private Instant createdAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSiteId() { return siteId; }
    public void setSiteId(String siteId) { this.siteId = siteId; }
    public String getRobotModel() { return robotModel; }
    public void setRobotModel(String robotModel) { this.robotModel = robotModel; }
    public int getSrid() { return srid; }
    public void setSrid(int srid) { this.srid = srid; }
    public double getOriginX() { return originX; }
    public void setOriginX(double originX) { this.originX = originX; }
    public double getOriginY() { return originY; }
    public void setOriginY(double originY) { this.originY = originY; }
    public double getOriginZ() { return originZ; }
    public void setOriginZ(double originZ) { this.originZ = originZ; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
