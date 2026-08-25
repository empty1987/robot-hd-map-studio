package com.hdmapstudio.studioapi.validation;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * revision_snapshot 表的实体映射(M2-1)。
 *
 * <p>主键由服务端生成(不是数据库默认值),必须实现 {@link Persistable} 显式声明
 * 新增 vs 更新——否则 Spring Data JDBC 会把首次插入误判为"已存在,应 UPDATE",
 * 导致数据静默丢失。M1-1/M1-2 已在 EditOperationEntity/SemanticFeatureEntity
 * 上踩过同一个坑。
 *
 * <p>本实体**只增不改**:快照是冻结的历史事实,没有任何合法的更新路径。因此
 * 不提供 setter 之外的修改语义,{@link PersistenceCreator} 构造器仅用于读取。
 */
@Table("revision_snapshot")
public class RevisionSnapshotEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private String snapshotHash;
    private String content;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public RevisionSnapshotEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public RevisionSnapshotEntity(
            UUID id, UUID revisionId, String snapshotHash, String content, Instant createdAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.snapshotHash = snapshotHash;
        this.content = content;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public String getSnapshotHash() { return snapshotHash; }
    public void setSnapshotHash(String snapshotHash) { this.snapshotHash = snapshotHash; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() { return isNew; }
}
