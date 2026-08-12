package com.hdmapstudio.studioapi.revision;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * RevisionModule 业务服务(M1-1)。
 *
 * <p>只管草稿/锁/版本号/操作日志的"日志层"逻辑,完全不解释
 * {@code edit_operation.type}/{@code payload} 的语义——这是刻意的模块边界,
 * M1-2 的 FeatureModule 会直接调用本类方法完成锁/版本校验,不会修改本类
 * 任何一行代码。
 */
@Service
public class RevisionService {

    /** 编辑锁 TTL。前端心跳续期间隔(15 秒)是 M1-4 的职责,这里只定义后端 TTL。 */
    private static final Duration LOCK_TTL = Duration.ofSeconds(45);

    private final MapRevisionRepository revisionRepository;
    private final SessionService sessionService;

    public RevisionService(
            MapRevisionRepository revisionRepository, SessionService sessionService) {
        this.revisionRepository = revisionRepository;
        this.sessionService = sessionService;
    }

    /**
     * 获取或续期编辑锁。若该会话尚无草稿,原子创建一个(version=0)并把会话状态
     * 推进到 EDITING。
     *
     * <p>行为(按 entity 是否新建、锁是否被他人持有且未过期 两个维度分支):
     * <ul>
     *   <li>会话不存在 → 委托 {@link SessionService#getSessionOrThrow} 抛 404 SESSION_NOT_FOUND;</li>
     *   <li>无锁、或锁已过期、或新建草稿 → 签发新 lockToken;</li>
     *   <li>锁被同一 actorSubject 持有且未过期 → 续期,lockToken 不变;</li>
     *   <li>锁被别的 actorSubject 持有且未过期 → 409 LOCK_CONFLICT。</li>
     * </ul>
     */
    public AcquireLockResponse acquireOrRenewLock(UUID sessionId, String actorSubject) {
        sessionService.getSessionOrThrow(sessionId);

        Instant now = Instant.now();
        MapRevisionEntity entity = revisionRepository.findBySessionId(sessionId).orElse(null);
        boolean isNewRevision = entity == null;

        if (isNewRevision) {
            entity = new MapRevisionEntity();
            entity.setSessionId(sessionId);
            entity.setVersion(0L);
            entity.setCreatedAt(now);
        }

        boolean lockActive =
                !isNewRevision
                        && entity.getLockToken() != null
                        && entity.getLockExpiresAt().isAfter(now);
        if (lockActive && !entity.getLockHolderSubject().equals(actorSubject)) {
            throw new ApiException(
                    ErrorCode.LOCK_CONFLICT,
                    HttpStatus.CONFLICT,
                    "草稿正被 " + entity.getLockHolderSubject() + " 编辑中");
        }

        // 新建草稿、或旧锁已过期/从未持有过锁:签发新令牌;
        // 锁被同一持有者持有且未过期(lockActive=true 且未抛异常到这里):续期,保留原令牌。
        if (!lockActive) {
            entity.setLockToken(UUID.randomUUID());
        }
        entity.setLockHolderSubject(actorSubject);
        entity.setLockExpiresAt(now.plus(LOCK_TTL));
        entity.setUpdatedAt(now);
        MapRevisionEntity saved = revisionRepository.save(entity);

        if (isNewRevision) {
            sessionService.markEditingStarted(sessionId);
        }

        AcquireLockResponse response = new AcquireLockResponse();
        response.setRevisionId(saved.getId());
        response.setLockToken(saved.getLockToken());
        response.setExpiresAt(saved.getLockExpiresAt().atOffset(ZoneOffset.UTC));
        response.setVersion(saved.getVersion());
        return response;
    }

    /**
     * 释放编辑锁。要求携带当前持有的 lockToken——不匹配或已过期都视为
     * LOCK_CONFLICT(避免释放掉别人刚获取的新锁,或对一个已经不存在的锁
     * 报出误导性的成功)。
     */
    public void releaseLock(UUID revisionId, UUID lockToken) {
        MapRevisionEntity entity = getRevisionEntityOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        entity.setLockToken(null);
        entity.setLockHolderSubject(null);
        entity.setLockExpiresAt(null);
        entity.setUpdatedAt(Instant.now());
        revisionRepository.save(entity);
    }

    /** 按 ID 读取草稿实体,不存在抛 404 REVISION_NOT_FOUND。 */
    private MapRevisionEntity getRevisionEntityOrThrow(UUID revisionId) {
        return revisionRepository
                .findById(revisionId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        ErrorCode.REVISION_NOT_FOUND,
                                        HttpStatus.NOT_FOUND,
                                        "草稿不存在: " + revisionId));
    }

    /**
     * 校验调用方携带的 lockToken 与当前持有的锁匹配且未过期。
     * Task 5 的 submitOperations 复用这段校验,保证"提交操作"与"释放锁"
     * 走同一套锁有效性判定,不会出现两处逻辑不一致的漂移。
     */
    private void requireValidLock(MapRevisionEntity entity, UUID lockToken) {
        Instant now = Instant.now();
        boolean valid =
                entity.getLockToken() != null
                        && entity.getLockToken().equals(lockToken)
                        && entity.getLockExpiresAt() != null
                        && entity.getLockExpiresAt().isAfter(now);
        if (!valid) {
            throw new ApiException(
                    ErrorCode.LOCK_CONFLICT, HttpStatus.CONFLICT, "编辑锁未持有或已过期");
        }
    }
}
