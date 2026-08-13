package com.hdmapstudio.studioapi.revision;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * edit_operation 表的实体映射(M1-1 RevisionModule)。
 *
 * <p>主键 id 是客户端生成的 operationId(幂等去重键),不是数据库自增/默认值。
 * Spring Data JDBC 默认按"id 是否为 null"判断新增 vs 更新——客户端提供的
 * 非空 id 会被误判为"已存在,应执行 UPDATE"(实际不存在,UPDATE 匹配 0 行,
 * 数据静默丢失、不报错)。实现 {@link Persistable} 显式声明:通过无参构造器
 * 新建的实例(尚未持久化)永远是新增;只有 Spring Data JDBC 从数据库查询结果
 * 重建的实例(经由 {@link PersistenceCreator} 标注的构造器)才视为已存在。
 * 本模块从不修改已入库的操作记录(只追加),这个区分足够正确。
 *
 * <p><b>给 M1-2 的注意事项</b>:{@code isNew} 是 final,插入成功后**不会**翻转为
 * false。因此 {@code saveAll(...)} 的返回实例不可以再次 {@code save()} ——那会被
 * 当成新增再插一次,撞主键报错。要修改已入库记录,必须先从仓储查回来
 * (走 {@link PersistenceCreator} 构造器的实例才是 isNew=false)。
 */
@Table("edit_operation")
public class EditOperationEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID revisionId;
    private long sequence;
    private String type;
    private String payload;
    private String actorSubject;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public EditOperationEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public EditOperationEntity(
            UUID id,
            UUID revisionId,
            long sequence,
            String type,
            String payload,
            String actorSubject,
            Instant createdAt) {
        this.id = id;
        this.revisionId = revisionId;
        this.sequence = sequence;
        this.type = type;
        this.payload = payload;
        this.actorSubject = actorSubject;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRevisionId() { return revisionId; }
    public void setRevisionId(UUID revisionId) { this.revisionId = revisionId; }
    public long getSequence() { return sequence; }
    public void setSequence(long sequence) { this.sequence = sequence; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }
    public String getActorSubject() { return actorSubject; }
    public void setActorSubject(String actorSubject) { this.actorSubject = actorSubject; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
