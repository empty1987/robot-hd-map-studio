package com.hdmapstudio.studioapi.revision;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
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
    private final EditOperationRepository operationRepository;
    private final SessionService sessionService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public RevisionService(
            MapRevisionRepository revisionRepository,
            EditOperationRepository operationRepository,
            SessionService sessionService,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.revisionRepository = revisionRepository;
        this.operationRepository = operationRepository;
        this.sessionService = sessionService;
        this.objectMapper = objectMapper;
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

    /**
     * 幂等提交一批编辑操作。整批在一次调用里原子应用:锁校验和版本校验都
     * 通过后,才会真正写入 edit_operation 并推进 version;任一校验失败,
     * 不产生任何写入。
     *
     * <p>幂等去重发生在两个层面:(1)同一批次内按 operationId 去重(客户端 bug
     * 导致的批内重复,只应用一次);(2)跨请求去重——先查询哪些 operationId
     * 已经在数据库里,只应用没见过的。如果整批(去重后)都已存在,视为纯网络
     * 重试,直接返回当前 version,appliedCount=0,不再 +1。
     */
    public SubmitOperationsResponse submitOperations(
            UUID revisionId,
            UUID lockToken,
            long expectedVersion,
            String actorSubject,
            java.util.List<com.hdmapstudio.studioapi.contracts.EditOperationInput> operations) {
        MapRevisionEntity entity = getRevisionEntityOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        // 批内去重:同一 operationId 重复出现时只保留第一次。
        java.util.Map<UUID, com.hdmapstudio.studioapi.contracts.EditOperationInput> distinctByOperationId =
                new java.util.LinkedHashMap<>();
        for (var op : operations) {
            distinctByOperationId.putIfAbsent(op.getOperationId(), op);
        }

        java.util.Set<UUID> existingIds = new java.util.HashSet<>();
        operationRepository.findAllById(distinctByOperationId.keySet())
                .forEach(existing -> existingIds.add(existing.getId()));

        var newOps =
                distinctByOperationId.values().stream()
                        .filter(op -> !existingIds.contains(op.getOperationId()))
                        .toList();

        SubmitOperationsResponse response = new SubmitOperationsResponse();
        if (newOps.isEmpty()) {
            // 去重后批次内没有任何"没见过"的操作:视为纯网络重试,不做版本校验
            // ——即使客户端携带的 expectedVersion 已经落后于当前 version,也不
            // 应该报冲突,因为这批操作确实已经全部生效过了,直接返回当前状态。
            response.setVersion(entity.getVersion());
            response.setAppliedCount(0);
            return response;
        }

        // 只有当这批里确实存在需要真正写入的新操作时,才校验 expectedVersion——
        // 这保证了"整批原子提交、单个 ETag"语义:一旦有新内容要落盘,必须基于
        // 调用方认知的版本号做乐观并发校验,过期则整批拒绝、不产生任何写入。
        if (entity.getVersion() != expectedVersion) {
            throw new ApiException(
                    ErrorCode.REVISION_CONFLICT,
                    HttpStatus.CONFLICT,
                    "版本已过期,当前版本: " + entity.getVersion());
        }

        long nextSequence =
                operationRepository
                        .findFirstByRevisionIdOrderBySequenceDesc(revisionId)
                        .map(op -> op.getSequence() + 1)
                        .orElse(0L);

        Instant now = Instant.now();
        java.util.List<EditOperationEntity> toSave = new java.util.ArrayList<>();
        for (var input : newOps) {
            EditOperationEntity op = new EditOperationEntity();
            op.setId(input.getOperationId());
            op.setRevisionId(revisionId);
            op.setSequence(nextSequence);
            nextSequence += 1;
            op.setType(input.getType());
            op.setPayload(writePayload(input));
            op.setActorSubject(actorSubject);
            op.setCreatedAt(now);
            toSave.add(op);
        }
        operationRepository.saveAll(toSave);

        entity.setVersion(entity.getVersion() + 1);
        entity.setUpdatedAt(now);
        MapRevisionEntity saved = revisionRepository.save(entity);

        response.setVersion(saved.getVersion());
        response.setAppliedCount(newOps.size());
        return response;
    }

    /** 按 ID 读取草稿详情,不存在抛 404 REVISION_NOT_FOUND。 */
    public com.hdmapstudio.studioapi.contracts.MapRevision getRevisionOrThrow(UUID revisionId) {
        return toApiModel(getRevisionEntityOrThrow(revisionId));
    }

    /** 实体 → contracts MapRevision 模型。lockExpiresAt 为 null 时保持 null,不做兜底值。 */
    private com.hdmapstudio.studioapi.contracts.MapRevision toApiModel(MapRevisionEntity entity) {
        var model = new com.hdmapstudio.studioapi.contracts.MapRevision();
        model.setId(entity.getId());
        model.setSessionId(entity.getSessionId());
        model.setVersion(entity.getVersion());
        model.setLockHolderSubject(entity.getLockHolderSubject());
        model.setLockExpiresAt(
                entity.getLockExpiresAt() == null
                        ? null
                        : entity.getLockExpiresAt().atOffset(ZoneOffset.UTC));
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        model.setUpdatedAt(entity.getUpdatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }

    /** 把 payload(Map&lt;String,Object&gt;)序列化成字符串存入 TEXT 列。 */
    private String writePayload(com.hdmapstudio.studioapi.contracts.EditOperationInput input) {
        try {
            return objectMapper.writeValueAsString(input.getPayload());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "操作序列化失败");
        }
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
