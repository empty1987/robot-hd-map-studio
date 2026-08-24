package com.hdmapstudio.studioapi.mappackage;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_package 表的实体映射(M2-6)。
 *
 * <p>本表只 INSERT 不 UPDATE(每条记录代表一次构建尝试的终态,READY/FAILED 一旦写入
 * 不再修改;重新构建走幂等查询直接返回既有记录,不产生第二条 UPDATE 路径)。
 * 照抄 {@code ValidationRunEntity} 的 {@link Persistable} + {@link PersistenceCreator}
 * 写法保持团队认知一致,即使本表理论上可以省略这层(Spring Data JDBC 默认按 id 是否
 * 为 null 判断新建)。
 */
@Table("map_package")
public class MapPackageEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID validationRunId;
    private UUID revisionId;
    private UUID pointCloudAssetId;
    private String status;
    private String osmObjectKey;
    private String lanelet2Sha256;
    private String pointCloudSha256;
    private String ruleSetVersion;
    private String issuesJson;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public MapPackageEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public MapPackageEntity(
            UUID id,
            UUID validationRunId,
            UUID revisionId,
            UUID pointCloudAssetId,
            String status,
            String osmObjectKey,
            String lanelet2Sha256,
            String pointCloudSha256,
            String ruleSetVersion,
            String issuesJson,
            Instant createdAt) {
        this.id = id;
        this.validationRunId = validationRunId;
        this.revisionId = revisionId;
        this.pointCloudAssetId = pointCloudAssetId;
        this.status = status;
        this.osmObjectKey = osmObjectKey;
        this.lanelet2Sha256 = lanelet2Sha256;
        this.pointCloudSha256 = pointCloudSha256;
        this.ruleSetVersion = ruleSetVersion;
        this.issuesJson = issuesJson;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getValidationRunId() { return validationRunId; }
    public void setValidationRunId(UUID validationRunId) { this.validationRunId = validationRunId; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public UUID getPointCloudAssetId() { return pointCloudAssetId; }
    public void setPointCloudAssetId(UUID pointCloudAssetId) { this.pointCloudAssetId = pointCloudAssetId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getOsmObjectKey() { return osmObjectKey; }
    public void setOsmObjectKey(String osmObjectKey) { this.osmObjectKey = osmObjectKey; }
    public String getLanelet2Sha256() { return lanelet2Sha256; }
    public void setLanelet2Sha256(String lanelet2Sha256) { this.lanelet2Sha256 = lanelet2Sha256; }
    public String getPointCloudSha256() { return pointCloudSha256; }
    public void setPointCloudSha256(String pointCloudSha256) { this.pointCloudSha256 = pointCloudSha256; }
    public String getRuleSetVersion() { return ruleSetVersion; }
    public void setRuleSetVersion(String ruleSetVersion) { this.ruleSetVersion = ruleSetVersion; }
    public String getIssuesJson() { return issuesJson; }
    public void setIssuesJson(String issuesJson) { this.issuesJson = issuesJson; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() { return isNew; }
}
