package com.hdmapstudio.studioapi.revision;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.EditOperationInput;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapRevision;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import com.hdmapstudio.studioapi.session.SessionService;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * RevisionModule 业务服务(M1-1)。
 *
 * <p>只管草稿/锁/版本号/操作日志的"日志层"逻辑,完全不解释
 * {@code edit_operation.type}/{@code payload} 的语义——这是刻意的模块边界,
 * M1-2 的 FeatureModule 会直接调用本类方法完成锁/版本校验,不会修改本类
 * 任何一行代码。
 *
 * <p><b>事务与并发</b>:三个写方法都带 {@code @Transactional},并通过
 * {@code SELECT ... FOR UPDATE} 锁住要改的行。这是设计规格"处理流程(单个数据库
 * 事务)"与"整批原子提交"的落地:没有事务边界时,写操作日志与推进 version 是
 * 两次独立自动提交(中间失败会留下悬挂操作),而且"读 version → 比较 → 写 version"
 * 之间存在竞态(并发批次会双双通过版本校验、双双写入,version 却只涨一次)。
 * M1-2 的 FeatureModule 在同一事务里追加写自己的表,也依赖这个边界。
 */
@Service
public class RevisionService {

    /** 编辑锁 TTL。前端心跳续期间隔(15 秒)是 M1-4 的职责,这里只定义后端 TTL。 */
    private static final Duration LOCK_TTL = Duration.ofSeconds(45);

    private final MapRevisionRepository revisionRepository;
    private final EditOperationRepository operationRepository;
    private final SessionService sessionService;
    private final ObjectMapper objectMapper;

    public RevisionService(
            MapRevisionRepository revisionRepository,
            EditOperationRepository operationRepository,
            SessionService sessionService,
            ObjectMapper objectMapper) {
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
     *   <li>会话不存在 → 抛 404 SESSION_NOT_FOUND;</li>
     *   <li>会话尚未绑定点云资产 → 400 ASSET_INCOMPLETE(见下);</li>
     *   <li>无锁、或锁已过期、或新建草稿 → 签发新 lockToken;</li>
     *   <li>锁被同一 actorSubject 持有且未过期 → 续期,lockToken 不变;</li>
     *   <li>锁被别的 actorSubject 持有且未过期 → 409 LOCK_CONFLICT。</li>
     * </ul>
     *
     * <p>拒绝为"尚未绑定点云资产"的会话开草稿,是为了守住 CLAUDE.md 冻结的核心
     * 不变量:草稿必须绑定 pointCloudAssetId / SHA256 / 坐标基准构成的可追溯哈希链,
     * 任一环缺失即视为错误。放行的话会产出一份永远无法通过 M2 校验的草稿。
     *
     * <p>先对会话行加行锁:首次获取锁时草稿行还不存在,无法锁草稿,用会话行作为
     * 串行化点,避免两个编辑者同时插入草稿撞 UNIQUE(session_id)。
     */
    @Transactional
    public AcquireLockResponse acquireOrRenewLock(UUID sessionId, String actorSubject) {
        MapSession session = sessionService.lockSessionForUpdate(sessionId);
        if (session.getPointCloudAssetId() == null) {
            throw new ApiException(
                    ErrorCode.ASSET_INCOMPLETE,
                    HttpStatus.BAD_REQUEST,
                    "会话尚未绑定点云资产,无法开始编辑: " + sessionId);
        }

        Instant now = Instant.now();
        // 加行锁读:本方法最后会整行回写草稿。若读的是未加锁的快照,一次心跳续期
        // 就可能把并发 submitOperations 刚 +1 的 version 覆盖回旧值(丢失更新)。
        MapRevisionEntity entity = revisionRepository.findBySessionIdForUpdate(sessionId).orElse(null);
        boolean isNewRevision = entity == null;

        if (isNewRevision) {
            entity = new MapRevisionEntity();
            entity.setSessionId(sessionId);
            entity.setVersion(0L);
            entity.setCreatedAt(now);
        }

        boolean lockActive = isLockActive(entity, now);
        if (lockActive && !actorSubject.equals(entity.getLockHolderSubject())) {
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
    @Transactional
    public void releaseLock(UUID revisionId, UUID lockToken) {
        MapRevisionEntity entity = getRevisionEntityForUpdateOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        entity.setLockToken(null);
        entity.setLockHolderSubject(null);
        entity.setLockExpiresAt(null);
        entity.setUpdatedAt(Instant.now());
        revisionRepository.save(entity);
    }

    /**
     * 幂等提交一批编辑操作。整批在一个事务里原子应用:锁校验和版本校验都
     * 通过后,才会真正写入 edit_operation 并推进 version;任一校验失败,
     * 不产生任何写入。
     *
     * <p>幂等去重发生在两个层面:(1)同一批次内按 operationId 去重(客户端 bug
     * 导致的批内重复,只应用一次);(2)跨请求去重——先查询哪些 operationId
     * 已经在**本草稿**里,只应用没见过的。如果整批(去重后)都已存在,视为纯网络
     * 重试,直接返回当前 version,appliedCount=0,不再 +1。
     *
     * <p>去重必须按草稿收敛:operationId 是全局主键,若某个 id 已存在于**别的**
     * 草稿下(M1-4 断网重放队列在草稿切换后重放,是真实触发路径),把它当成
     * "已应用"会让整批被静默吞掉、客户端却收到成功——因此显式拒绝为 400。
     */
    @Transactional
    public SubmitOperationsResponse submitOperations(
            UUID revisionId,
            UUID lockToken,
            long expectedVersion,
            String actorSubject,
            List<EditOperationInput> operations) {
        MapRevisionEntity entity = getRevisionEntityForUpdateOrThrow(revisionId);
        requireValidLock(entity, lockToken);

        // 批内去重:同一 operationId 重复出现时只保留第一次。
        Map<UUID, EditOperationInput> distinctByOperationId = new LinkedHashMap<>();
        for (EditOperationInput op : operations) {
            distinctByOperationId.putIfAbsent(op.getOperationId(), op);
        }

        // 一次查询同时回答两个问题:哪些 id 已存在、它们属于哪个草稿。
        Map<UUID, UUID> owningRevisionByOperationId = new HashMap<>();
        operationRepository
                .findAllById(distinctByOperationId.keySet())
                .forEach(
                        existing ->
                                owningRevisionByOperationId.put(
                                        existing.getId(), existing.getRevisionId()));

        List<UUID> foreignOperationIds =
                owningRevisionByOperationId.entrySet().stream()
                        .filter(e -> !revisionId.equals(e.getValue()))
                        .map(Map.Entry::getKey)
                        .sorted()
                        .toList();
        if (!foreignOperationIds.isEmpty()) {
            throw new ApiException(
                    ErrorCode.VALIDATION_ERROR,
                    HttpStatus.BAD_REQUEST,
                    "批次中的 operationId 已归属其它草稿,拒绝整批提交",
                    Map.of(
                            "conflictingOperationIds",
                            foreignOperationIds.stream().map(UUID::toString).toList()));
        }

        Set<UUID> alreadyAppliedIds = owningRevisionByOperationId.keySet();
        List<EditOperationInput> newOps =
                distinctByOperationId.values().stream()
                        .filter(op -> !alreadyAppliedIds.contains(op.getOperationId()))
                        .collect(Collectors.toList());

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
            // 当前版本号放进结构化 details,前端据此直接 rebase,不必解析中文文案。
            throw new ApiException(
                    ErrorCode.REVISION_CONFLICT,
                    HttpStatus.CONFLICT,
                    "版本已过期,当前版本: " + entity.getVersion(),
                    Map.of("currentVersion", entity.getVersion()));
        }

        long nextSequence =
                operationRepository
                        .findFirstByRevisionIdOrderBySequenceDesc(revisionId)
                        .map(op -> op.getSequence() + 1)
                        .orElse(0L);

        Instant now = Instant.now();
        List<EditOperationEntity> toSave = new ArrayList<>();
        for (EditOperationInput input : newOps) {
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

    /** 按 ID 读取草稿详情,不存在抛 404 REVISION_NOT_FOUND。只读,不加行锁。 */
    @Transactional(readOnly = true)
    public MapRevision getRevisionOrThrow(UUID revisionId) {
        return toApiModel(
                revisionRepository
                        .findById(revisionId)
                        .orElseThrow(() -> revisionNotFound(revisionId)));
    }

    /**
     * 按会话 id 读取草稿实体(只读,不加行锁)。
     *
     * <p>与 {@link #getRevisionOrThrow(UUID)} 的区别:那个按草稿 id 查、返回契约模型;
     * 这个按会话 id 查、返回实体,供同进程内的其他 Service(M2 ValidationModule)
     * 拿 revisionId 与 version。只读路径不需要 FOR UPDATE 行锁。
     */
    @Transactional(readOnly = true)
    public MapRevisionEntity getRevisionEntityBySessionOrThrow(UUID sessionId) {
        return revisionRepository
                .findBySessionId(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.REVISION_NOT_FOUND,
                        HttpStatus.NOT_FOUND,
                        "会话尚未创建草稿"));
    }

    /**
     * 按草稿 ID 读取草稿实体(只读,不加行锁),不存在抛 404 REVISION_NOT_FOUND。
     *
     * <p>与 {@link #getRevisionEntityBySessionOrThrow(UUID)} 的区别:那个按会话 id 查;
     * 这个按草稿 id 查。供 ApprovalModule 等同进程服务通过 revisionId 取对应的
     * sessionId(审批通过后推进会话状态时需要)。只读路径不需要 FOR UPDATE 行锁。
     */
    @Transactional(readOnly = true)
    public MapRevisionEntity getRevisionEntityOrThrow(UUID revisionId) {
        return revisionRepository
                .findById(revisionId)
                .orElseThrow(() -> revisionNotFound(revisionId));
    }

    /** 实体 → contracts MapRevision 模型。lockExpiresAt 为 null 时保持 null,不做兜底值。 */
    private MapRevision toApiModel(MapRevisionEntity entity) {
        MapRevision model = new MapRevision();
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
    private String writePayload(EditOperationInput input) {
        try {
            return objectMapper.writeValueAsString(input.getPayload());
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, "操作序列化失败");
        }
    }

    /**
     * 按 ID 读取草稿实体**并加行锁**,不存在抛 404 REVISION_NOT_FOUND。
     * 所有写路径都必须走这个方法,保证锁校验/版本校验/写入看到同一份快照。
     */
    private MapRevisionEntity getRevisionEntityForUpdateOrThrow(UUID revisionId) {
        return revisionRepository
                .findByIdForUpdate(revisionId)
                .orElseThrow(() -> revisionNotFound(revisionId));
    }

    private ApiException revisionNotFound(UUID revisionId) {
        return new ApiException(
                ErrorCode.REVISION_NOT_FOUND, HttpStatus.NOT_FOUND, "草稿不存在: " + revisionId);
    }

    /**
     * 当前是否有人持有未过期的锁(不关心是谁)。
     * 三列同生同灭,但逐个判空,不依赖这个约定——{@link #requireValidLock} 也是同样的
     * 防御姿态,两处保持一致,避免出现"一处信任、一处不信任"的漂移。
     */
    private boolean isLockActive(MapRevisionEntity entity, Instant now) {
        return entity.getLockToken() != null
                && entity.getLockExpiresAt() != null
                && entity.getLockExpiresAt().isAfter(now);
    }

    /**
     * 校验调用方携带的 lockToken 与当前持有的锁匹配且未过期。
     * submitOperations 与 releaseLock 复用这段校验,保证"提交操作"与"释放锁"
     * 走同一套锁有效性判定,不会出现两处逻辑不一致的漂移。
     */
    private void requireValidLock(MapRevisionEntity entity, UUID lockToken) {
        boolean valid =
                isLockActive(entity, Instant.now()) && entity.getLockToken().equals(lockToken);
        if (!valid) {
            throw new ApiException(
                    ErrorCode.LOCK_CONFLICT, HttpStatus.CONFLICT, "编辑锁未持有或已过期");
        }
    }
}
