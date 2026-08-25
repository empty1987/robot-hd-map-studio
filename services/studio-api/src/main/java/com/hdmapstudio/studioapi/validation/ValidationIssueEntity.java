package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * validation_issue 表的实体映射(M2-1)。
 *
 * <p>anchor 三分量在数据库里是三个独立的 DOUBLE PRECISION 列,不是嵌套对象——
 * Spring Data JDBC 不支持无表嵌入对象的自动映射,拆成三列是最直接的方式;
 * 转成契约的 ValidationIssueAnchor 由 Service 层负责。
 *
 * <p>featureId 可空:INPUT-0xx 这类问题不属于任何单个对象。
 */
@Table("validation_issue")
public class ValidationIssueEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID validationRunId;
    private String code;
    private String severity;
    private String message;
    private UUID featureId;
    private double anchorX;
    private double anchorY;
    private double anchorZ;

    @Transient private final boolean isNew;

    public ValidationIssueEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ValidationIssueEntity(
            UUID id,
            UUID validationRunId,
            String code,
            String severity,
            String message,
            UUID featureId,
            double anchorX,
            double anchorY,
            double anchorZ) {
        this.id = id;
        this.validationRunId = validationRunId;
        this.code = code;
        this.severity = severity;
        this.message = message;
        this.featureId = featureId;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getValidationRunId() { return validationRunId; }
    public void setValidationRunId(UUID validationRunId) { this.validationRunId = validationRunId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public UUID getFeatureId() { return featureId; }
    public void setFeatureId(UUID featureId) { this.featureId = featureId; }
    public double getAnchorX() { return anchorX; }
    public void setAnchorX(double anchorX) { this.anchorX = anchorX; }
    public double getAnchorY() { return anchorY; }
    public void setAnchorY(double anchorY) { this.anchorY = anchorY; }
    public double getAnchorZ() { return anchorZ; }
    public void setAnchorZ(double anchorZ) { this.anchorZ = anchorZ; }

    @Override
    public boolean isNew() { return isNew; }
}
