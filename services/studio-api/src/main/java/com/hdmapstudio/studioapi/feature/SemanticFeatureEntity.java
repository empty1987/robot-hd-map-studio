package com.hdmapstudio.studioapi.feature;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * semantic_feature 表的实体映射(M1-2 FeatureModule)。
 *
 * <p>主键 id 是客户端生成的 featureId(创建操作携带),不是数据库自增/默认值——
 * 与 M1-1 {@code EditOperationEntity} 同样的原因,必须实现 {@link Persistable}
 * 显式声明新增 vs 更新,否则 Spring Data JDBC 会把首次插入误判成"已存在,应
 * UPDATE",导致数据静默丢失。
 *
 * <p>与 {@code EditOperationEntity}(只追加、从不修改)不同,本实体**会**被更新
 * (`UPDATE_FEATURE`/`DELETE_FEATURE` 都是原地更新已存在的行)——通过仓储
 * {@code findById} 查回来的实例(走 {@link PersistenceCreator} 构造器)
 * {@code isNew()} 为 false,修改字段后 {@code save()} 会正确执行 UPDATE。
 */
@Table("semantic_feature")
public class SemanticFeatureEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String featureType;
    private String geometry;
    private String properties;
    private UUID createdByOperationId;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant deletedAt;

    @Transient private final boolean isNew;

    public SemanticFeatureEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public SemanticFeatureEntity(
            UUID id,
            UUID revisionId,
            String featureType,
            String geometry,
            String properties,
            UUID createdByOperationId,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.featureType = featureType;
        this.geometry = geometry;
        this.properties = properties;
        this.createdByOperationId = createdByOperationId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.deletedAt = deletedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getFeatureType() { return featureType; }
    public void setFeatureType(String featureType) { this.featureType = featureType; }
    public String getGeometry() { return geometry; }
    public void setGeometry(String geometry) { this.geometry = geometry; }
    public String getProperties() { return properties; }
    public void setProperties(String properties) { this.properties = properties; }
    public UUID getCreatedByOperationId() { return createdByOperationId; }
    public void setCreatedByOperationId(UUID createdByOperationId) { this.createdByOperationId = createdByOperationId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
