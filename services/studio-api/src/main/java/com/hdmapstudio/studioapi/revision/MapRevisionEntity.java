package com.hdmapstudio.studioapi.revision;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_revision 表的实体映射(M1-1 RevisionModule)。
 *
 * <p>id 由数据库 {@code DEFAULT gen_random_uuid()} 生成(不在 Java 侧手动赋值),
 * 与 {@code MapSessionEntity}/{@code MapProjectEntity} 保持同样的约定,
 * 使 Spring Data JDBC 能按"id 是否为 null"正确识别新增 vs 更新。
 *
 * <p>lock_token/lock_holder_subject/lock_expires_at 三列共同表示锁状态,
 * 未持有锁时三者均为 null。
 */
@Table("map_revision")
public class MapRevisionEntity {

    @Id private UUID id;
    private UUID sessionId;
    private long version;
    private UUID lockToken;
    private String lockHolderSubject;
    private Instant lockExpiresAt;
    private Instant createdAt;
    private Instant updatedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSessionId() { return sessionId; }
    public void setSessionId(UUID sessionId) { this.sessionId = sessionId; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public UUID getLockToken() { return lockToken; }
    public void setLockToken(UUID lockToken) { this.lockToken = lockToken; }
    public String getLockHolderSubject() { return lockHolderSubject; }
    public void setLockHolderSubject(String lockHolderSubject) { this.lockHolderSubject = lockHolderSubject; }
    public Instant getLockExpiresAt() { return lockExpiresAt; }
    public void setLockExpiresAt(Instant lockExpiresAt) { this.lockExpiresAt = lockExpiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
