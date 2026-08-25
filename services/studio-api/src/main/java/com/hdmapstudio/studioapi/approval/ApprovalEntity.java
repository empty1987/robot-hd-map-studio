package com.hdmapstudio.studioapi.approval;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_approval 表的实体映射(M3-A)。
 *
 * <p>追加式决议日志:本表的行内容一旦写入不再修改,唯一会被 UPDATE 的是
 * superseded 标志(改判时把旧行置 true)。审计据此可完整重建决议历史。
 *
 * <p>写法照抄 {@code MapPackageEntity} 的 Persistable + PersistenceCreator。
 */
@Table("map_approval")
public class ApprovalEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID mapPackageId;
    private String decision;
    private String decidedBy;
    private Instant decidedAt;
    private String reason;
    private String manifestJson;
    private String signature;
    private String signingKeyId;
    private boolean superseded;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public ApprovalEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ApprovalEntity(
            UUID id, UUID mapPackageId, String decision, String decidedBy, Instant decidedAt,
            String reason, String manifestJson, String signature, String signingKeyId,
            boolean superseded, Instant createdAt) {
        this.id = id;
        this.mapPackageId = mapPackageId;
        this.decision = decision;
        this.decidedBy = decidedBy;
        this.decidedAt = decidedAt;
        this.reason = reason;
        this.manifestJson = manifestJson;
        this.signature = signature;
        this.signingKeyId = signingKeyId;
        this.superseded = superseded;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override public UUID getId() { return id; }
    @Override public boolean isNew() { return isNew; }

    public void setId(UUID id) { this.id = id; }
    public UUID getMapPackageId() { return mapPackageId; }
    public void setMapPackageId(UUID mapPackageId) { this.mapPackageId = mapPackageId; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getManifestJson() { return manifestJson; }
    public void setManifestJson(String manifestJson) { this.manifestJson = manifestJson; }
    public String getSignature() { return signature; }
    public void setSignature(String signature) { this.signature = signature; }
    public String getSigningKeyId() { return signingKeyId; }
    public void setSigningKeyId(String signingKeyId) { this.signingKeyId = signingKeyId; }
    public boolean isSuperseded() { return superseded; }
    public void setSuperseded(boolean superseded) { this.superseded = superseded; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
