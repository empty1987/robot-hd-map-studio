package com.hdmapstudio.studioapi.session;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateOrigin;
import com.hdmapstudio.studioapi.contracts.CreateMapProjectRequest;
import com.hdmapstudio.studioapi.contracts.CreateMapSessionRequest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapProject;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 会话模块业务服务:项目与地图会话的创建/读取。
 *
 * <p>职责:
 * <ul>
 *   <li>创建 MapProject(写入 map_project 表,返回 contracts 模型);</li>
 *   <li>在指定项目下创建 MapSession(校验项目存在,写入 map_session 表,初始状态 ASSET_INGESTED);</li>
 *   <li>按 ID 读取 MapSession(不存在抛 SESSION_NOT_FOUND);</li>
 *   <li>绑定点云资产(Task 4 AssetModule 会调用)。</li>
 * </ul>
 *
 * <p>所有写操作在服务端生成 createdAt,客户端不可传入,保证时间来源可信。
 * 实体到 contracts 模型的转换在此层完成,控制器只搬运 HTTP 语义。
 */
@Service
public class SessionService {

    private final MapProjectRepository projectRepository;
    private final MapSessionRepository sessionRepository;

    // 构造器注入:Repository 由 Spring Data JDBC 自动实现,字段保持 final
    public SessionService(
            MapProjectRepository projectRepository, MapSessionRepository sessionRepository) {
        this.projectRepository = projectRepository;
        this.sessionRepository = sessionRepository;
    }

    /**
     * 创建地图项目。
     *
     * @param request 含 siteId/robotModel/srid/origin 的创建请求
     * @return contracts MapProject 模型(含服务端生成的 id 与 createdAt)
     */
    public MapProject createProject(CreateMapProjectRequest request) {
        MapProjectEntity entity = new MapProjectEntity();
        entity.setSiteId(request.getSiteId());
        entity.setRobotModel(request.getRobotModel());
        entity.setSrid(request.getSrid());
        // CoordinateOrigin 的 x/y/z 是 BigDecimal,实体用 double 存储,在此做精度转换
        entity.setOriginX(request.getOrigin().getX().doubleValue());
        entity.setOriginY(request.getOrigin().getY().doubleValue());
        entity.setOriginZ(request.getOrigin().getZ().doubleValue());
        entity.setCreatedAt(Instant.now());
        MapProjectEntity saved = projectRepository.save(entity);
        return toApiModel(saved);
    }

    /**
     * 在指定项目下创建地图会话。
     *
     * <p>会话初始状态固定为 ASSET_INGESTED,pointCloudAssetId 留空(由 Task 4 绑定)。
     *
     * @param projectId 所属项目 ID,不存在时抛 PROJECT_NOT_FOUND
     * @param request 可空,仅含 createdBy
     * @return contracts MapSession 模型
     */
    public MapSession createSession(UUID projectId, CreateMapSessionRequest request) {
        // 先校验项目存在,不存在抛 404 + PROJECT_NOT_FOUND
        projectRepository
                .findById(projectId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        ErrorCode.PROJECT_NOT_FOUND,
                                        HttpStatus.NOT_FOUND,
                                        "项目不存在: " + projectId));

        MapSessionEntity entity = new MapSessionEntity();
        entity.setProjectId(projectId);
        entity.setStatus(SessionStatus.ASSET_INGESTED.getValue());
        entity.setCreatedBy(request == null ? null : request.getCreatedBy());
        entity.setCreatedAt(Instant.now());
        MapSessionEntity saved = sessionRepository.save(entity);
        return toApiModel(saved);
    }

    /**
     * 按 ID 读取会话,不存在抛 SESSION_NOT_FOUND。
     *
     * <p>Task 4 AssetModule 会调用此方法校验 sessionId 存在性。
     */
    public MapSession getSessionOrThrow(UUID sessionId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        return toApiModel(entity);
    }

    /**
     * 按 ID 读取会话实体,不存在抛 SESSION_NOT_FOUND。
     *
     * <p>包级可见:供本模块内需要操作实体(如绑定资产)的方法调用,不向控制器暴露实体。
     */
    MapSessionEntity getSessionEntityOrThrow(UUID sessionId) {
        return sessionRepository
                .findById(sessionId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        ErrorCode.SESSION_NOT_FOUND,
                                        HttpStatus.NOT_FOUND,
                                        "会话不存在: " + sessionId));
    }

    /**
     * 带行锁读取会话(RevisionModule 获取编辑锁时调用)。
     *
     * <p>在调用方的事务内锁住这一行 map_session,使"查草稿 → 建草稿"这段临界区
     * 按会话串行化,避免两个编辑者同时首次抢锁时双双插入草稿、撞 UNIQUE(session_id)。
     * 必须在 {@code @Transactional} 内调用,否则 FOR UPDATE 的锁在语句结束即释放。
     *
     * <p>跨模块只暴露 contracts 模型,不外泄实体(与 {@link #getSessionOrThrow} 一致)。
     */
    public MapSession lockSessionForUpdate(UUID sessionId) {
        return toApiModel(
                sessionRepository
                        .findByIdForUpdate(sessionId)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                ErrorCode.SESSION_NOT_FOUND,
                                                HttpStatus.NOT_FOUND,
                                                "会话不存在: " + sessionId)));
    }

    /**
     * 将会话状态推进到 EDITING。
     *
     * <p>两个合法入口:(1) ASSET_INGESTED —— RevisionModule 首次创建草稿并取得
     * 编辑锁;(2) READY_FOR_APPROVAL —— 审批被拒后工程师重新取锁继续修改。
     *
     * <p>为什么拒绝审批时不由 ApprovalService 直接回退会话:那会让"拒绝后直接
     * 改判批准"失效(改判要求会话仍在 READY_FOR_APPROVAL)。会话回到 EDITING
     * 应由"人真的开始改了"驱动,而非由"被拒了"驱动。
     */
    public void markEditingStarted(UUID sessionId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        String current = entity.getStatus();
        if (SessionStatus.ASSET_INGESTED.getValue().equals(current)
                || SessionStatus.READY_FOR_APPROVAL.getValue().equals(current)) {
            entity.setStatus(SessionStatus.EDITING.getValue());
            sessionRepository.save(entity);
        }
    }

    /**
     * EDITING → VALIDATING(提交校验时由 ValidationService 调用)。
     *
     * <p>与 {@link #markEditingStarted} 同一形状:只在处于期望前置状态时才写,
     * 否则静默跳过,让重复调用与乱序调用都安全。
     */
    public void markValidating(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.EDITING, SessionStatus.VALIDATING);
    }

    /**
     * VALIDATING → EDITING(校验有阻塞项,退回修复)。
     *
     * <p>这条回退是必需项:不实现则会话永久停留 VALIDATING,而 markValidating
     * 的前置守卫是 EDITING,下次提交校验将推不动,状态机自锁。
     */
    public void markValidationBlocked(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.VALIDATING, SessionStatus.EDITING);
    }

    /**
     * VALIDATING → READY_FOR_APPROVAL(候选包构建成功后由 PackageService 调用)。
     *
     * <p>由 PackageService 而非 ValidationService 触发:蓝图 8.1 要求校验无阻塞项
     * **且** Builder 成功才算可审批,校验 PASSED 只是必要条件。
     */
    public void markReadyForApproval(UUID sessionId) {
        // D-FSM-7:发布 FAILED 后可重新走校验/构建/审批,故除 VALIDATING 外也接受 FAILED。
        // advanceIfCurrentStatusIs 只接受单一 from,这里改为显式判断(与 markEditingStarted 同形)。
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        String current = entity.getStatus();
        if (SessionStatus.VALIDATING.getValue().equals(current)
                || SessionStatus.FAILED.getValue().equals(current)) {
            entity.setStatus(SessionStatus.READY_FOR_APPROVAL.getValue());
            sessionRepository.save(entity);
        }
    }

    /** READY_FOR_APPROVAL → APPROVED(审批通过时由 ApprovalService 调用)。 */
    public void markApproved(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.READY_FOR_APPROVAL, SessionStatus.APPROVED);
    }

    /**
     * APPROVED → DEPLOYING(D-FSM-5:release-agent 触发成功后由 DeploymentService 调用)。
     *
     * <p>与其它推进方法同形:只在处于 APPROVED 时才写,否则静默跳过,保证重复触发安全。
     */
    public void markDeploying(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.APPROVED, SessionStatus.DEPLOYING);
    }

    /** DEPLOYING → DELIVERED(D-FSM-6:收到机器人加载 SUCCESS 回执)。 */
    public void markDelivered(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.DEPLOYING, SessionStatus.DELIVERED);
    }

    /**
     * DEPLOYING → FAILED(D-FSM-7:收到失败回执或超时判定)。
     *
     * <p>ROLLBACK_REQUESTED 是瞬时中间态,在会话侧不单独持久化:回滚决策由 DeploymentService
     * 在调用本方法前完成,会话只需落位到 FAILED 即可重新走校验/构建/审批(markReadyForApproval 接受 FAILED)。
     */
    public void markFailed(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.DEPLOYING, SessionStatus.FAILED);
    }

    /** 幂等 + 前置守卫的公共实现。 */
    private void advanceIfCurrentStatusIs(UUID sessionId, SessionStatus from, SessionStatus to) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        if (from.getValue().equals(entity.getStatus())) {
            entity.setStatus(to.getValue());
            sessionRepository.save(entity);
        }
    }

    /** 会话所属项目的机器人型号与坐标基准(签名清单需要,见 ManifestSigner)。 */
    public record SessionProjectContext(
            UUID projectId, String robotModel,
            int srid, double originX, double originY, double originZ) {}

    /**
     * 取会话所属项目的上下文。
     *
     * <p>契约模型 MapSession 不含 robotModel 与项目坐标基准(二者在 map_project 表),
     * 故 ApprovalService 不能用 getSessionOrThrow 代替本方法;它也不应直接访问
     * MapProjectRepository(跨模块边界)。
     */
    public SessionProjectContext getProjectContext(UUID sessionId) {
        MapSessionEntity session = getSessionEntityOrThrow(sessionId);
        MapProjectEntity project = projectRepository.findById(session.getProjectId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.PROJECT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "会话指向的项目不存在"));
        return new SessionProjectContext(
                project.getId(), project.getRobotModel(),
                project.getSrid(), project.getOriginX(), project.getOriginY(), project.getOriginZ());
    }

    /**
     * 为会话绑定点云资产(Task 4 AssetModule 调用)。
     *
     * <p>若资产 ID 未变则跳过写入,避免无意义 UPDATE。
     */
    public void bindPointCloudAsset(UUID sessionId, UUID assetId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        if (!assetId.equals(entity.getPointCloudAssetId())) {
            entity.setPointCloudAssetId(assetId);
            sessionRepository.save(entity);
        }
    }

    /** 实体 → contracts MapProject 模型。时间从 Instant 转 OffsetDateTime(UTC)。 */
    private MapProject toApiModel(MapProjectEntity entity) {
        MapProject model = new MapProject();
        model.setId(entity.getId());
        model.setSiteId(entity.getSiteId());
        model.setRobotModel(entity.getRobotModel());
        model.setSrid(entity.getSrid());
        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(entity.getSrid());
        // 实体 double → contracts BigDecimal,保持数值一致
        origin.setX(BigDecimal.valueOf(entity.getOriginX()));
        origin.setY(BigDecimal.valueOf(entity.getOriginY()));
        origin.setZ(BigDecimal.valueOf(entity.getOriginZ()));
        model.setOrigin(origin);
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }

    /** 实体 → contracts MapSession 模型。status 字符串 → SessionStatus 枚举。 */
    private MapSession toApiModel(MapSessionEntity entity) {
        MapSession model = new MapSession();
        model.setId(entity.getId());
        model.setProjectId(entity.getProjectId());
        model.setPointCloudAssetId(entity.getPointCloudAssetId());
        model.setStatus(SessionStatus.fromValue(entity.getStatus()));
        model.setCreatedBy(entity.getCreatedBy());
        model.setCreatedAt(entity.getCreatedAt().atOffset(ZoneOffset.UTC));
        return model;
    }
}
