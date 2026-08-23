package com.hdmapstudio.studioapi.validation;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * validation_run 表的实体映射(M2-1)。
 *
 * <p>与 RevisionSnapshotEntity 不同,本实体**会被更新**——M2-2 接上 Worker 后,
 * 校验完成时要把 status 从 RUNNING 改为 PASSED/BLOCKED/FAILED 并填 summary 与
 * finishedAt。通过 findById 查回来的实例走 {@link PersistenceCreator},
 * isNew 为 false,修改字段后 save() 会正确执行 UPDATE。
 *
 * <p>status 的四个取值语义见 V4 迁移注释;特别注意 BLOCKED(业务结论)与
 * FAILED(系统故障)不是同义词,不可互换。
 */
@Table("validation_run")
public class ValidationRunEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private UUID snapshotId;
    private String ruleSetVersion;
    private String status;
    private String summary;
    private Instant startedAt;
    private Instant finishedAt;

    @Transient private final boolean isNew;

    public ValidationRunEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ValidationRunEntity(
            UUID id,
            UUID revisionId,
            UUID snapshotId,
            String ruleSetVersion,
            String status,
            String summary,
            Instant startedAt,
            Instant finishedAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.snapshotId = snapshotId;
        this.ruleSetVersion = ruleSetVersion;
        this.status = status;
        this.summary = summary;
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public UUID getSnapshotId() { return snapshotId; }
    public void setSnapshotId(UUID snapshotId) { this.snapshotId = snapshotId; }
    public String getRuleSetVersion() { return ruleSetVersion; }
    public void setRuleSetVersion(String ruleSetVersion) { this.ruleSetVersion = ruleSetVersion; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }

    @Override
    public boolean isNew() { return isNew; }
}
