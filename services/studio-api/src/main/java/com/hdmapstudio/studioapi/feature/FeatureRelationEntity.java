package com.hdmapstudio.studioapi.feature;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * feature_relation 表的实体映射(M1-2 FeatureModule)。
 *
 * <p>与 {@link SemanticFeatureEntity} 同样的 {@link Persistable} 模式:主键
 * relationId 由客户端生成,{@code DELETE_RELATION} 与 {@code DELETE_FEATURE}
 * 级联删除都是原地更新 {@code deletedAt},需要区分新增 vs 更新。
 */
@Table("feature_relation")
public class FeatureRelationEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String relationType;
    private UUID fromFeatureId;
    private UUID toFeatureId;
    private UUID createdByOperationId;
    private Instant createdAt;
    private Instant deletedAt;

    @Transient private final boolean isNew;

    public FeatureRelationEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public FeatureRelationEntity(
            UUID id,
            UUID revisionId,
            String relationType,
            UUID fromFeatureId,
            UUID toFeatureId,
            UUID createdByOperationId,
            Instant createdAt,
            Instant deletedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.relationType = relationType;
        this.fromFeatureId = fromFeatureId;
        this.toFeatureId = toFeatureId;
        this.createdByOperationId = createdByOperationId;
        this.createdAt = createdAt;
        this.deletedAt = deletedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getRelationType() { return relationType; }
    public void setRelationType(String relationType) { this.relationType = relationType; }
    public UUID getFromFeatureId() { return fromFeatureId; }
    public void setFromFeatureId(UUID fromFeatureId) { this.fromFeatureId = fromFeatureId; }
    public UUID getToFeatureId() { return toFeatureId; }
    public void setToFeatureId(UUID toFeatureId) { this.toFeatureId = toFeatureId; }
    public UUID getCreatedByOperationId() { return createdByOperationId; }
    public void setCreatedByOperationId(UUID createdByOperationId) { this.createdByOperationId = createdByOperationId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
