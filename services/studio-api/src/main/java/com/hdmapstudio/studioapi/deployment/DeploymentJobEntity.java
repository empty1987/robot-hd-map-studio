package com.hdmapstudio.studioapi.deployment;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * deployment_job 表的实体映射(M3-B Task 4)。
 *
 * <p>发布工单:一次向 release-agent 推送候选包并等待回执的过程。绑定唯一 map_package
 * 与唯一回滚源(previous_stable_package_id)。状态机:
 * CREATED → DEPLOYING → {DELIVERED | ROLLBACK_REQUESTED → FAILED}。
 *
 * <p>写法照抄 {@code ApprovalEntity} / {@code MapPackageEntity} 的
 * {@link Persistable} + {@link PersistenceCreator} 模式:查出的实体 isNew=false → UPDATE;
 * 新建实体(isNew=true)→ INSERT。status 字段以 String 存储,对应 OpenAPI 生成的
 * DeploymentJobStatus 枚举值。
 */
@Table("deployment_job")
public class DeploymentJobEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID mapPackageId;
    private UUID mapSessionId;
    private String status;
    private UUID previousStablePackageId;
    private UUID currentStablePackageId;
    private String result;
    private String receiptPayload;
    private Instant triggeredAt;
    private Instant completedAt;
    private Instant createdAt;

    @Transient private final boolean isNew;

    /** 新建工单用:no-arg 构造器 isNew=true → INSERT 路径。 */
    public DeploymentJobEntity() {
        this.isNew = true;
    }

    /**
     * 从数据库读回时用:全字段构造,isNew=false → UPDATE 路径。
     * 字段顺序对齐 V7 表结构定义。isNew 不作为构造器参数(否则 Spring Data JDBC
     * 会尝试映射不存在的 is_new 列),而是在此处硬编码 false,照抄 ApprovalEntity。
     */
    @PersistenceCreator
    public DeploymentJobEntity(
            UUID id,
            UUID mapPackageId,
            UUID mapSessionId,
            String status,
            UUID previousStablePackageId,
            UUID currentStablePackageId,
            String result,
            String receiptPayload,
            Instant triggeredAt,
            Instant completedAt,
            Instant createdAt) {
        this.id = id;
        this.mapPackageId = mapPackageId;
        this.mapSessionId = mapSessionId;
        this.status = status;
        this.previousStablePackageId = previousStablePackageId;
        this.currentStablePackageId = currentStablePackageId;
        this.result = result;
        this.receiptPayload = receiptPayload;
        this.triggeredAt = triggeredAt;
        this.completedAt = completedAt;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getMapPackageId() {
        return mapPackageId;
    }

    public void setMapPackageId(UUID mapPackageId) {
        this.mapPackageId = mapPackageId;
    }

    public UUID getMapSessionId() {
        return mapSessionId;
    }

    public void setMapSessionId(UUID mapSessionId) {
        this.mapSessionId = mapSessionId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public UUID getPreviousStablePackageId() {
        return previousStablePackageId;
    }

    public void setPreviousStablePackageId(UUID previousStablePackageId) {
        this.previousStablePackageId = previousStablePackageId;
    }

    public UUID getCurrentStablePackageId() {
        return currentStablePackageId;
    }

    public void setCurrentStablePackageId(UUID currentStablePackageId) {
        this.currentStablePackageId = currentStablePackageId;
    }

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
    }

    public String getReceiptPayload() {
        return receiptPayload;
    }

    public void setReceiptPayload(String receiptPayload) {
        this.receiptPayload = receiptPayload;
    }

    public Instant getTriggeredAt() {
        return triggeredAt;
    }

    public void setTriggeredAt(Instant triggeredAt) {
        this.triggeredAt = triggeredAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
