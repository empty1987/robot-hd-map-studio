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
     * 将会话状态从 ASSET_INGESTED 推进到 EDITING(RevisionModule 首次为该会话
     * 创建草稿、成功获取编辑锁时调用)。已经是 EDITING 或更晚状态时不做任何
     * 改动,保证重复调用幂等——RevisionModule 只在"发现草稿不存在、新建"这
     * 一条路径调用它,但幂等性让这个方法本身不必依赖调用方保证只调一次。
     */
    public void markEditingStarted(UUID sessionId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        if (SessionStatus.ASSET_INGESTED.getValue().equals(entity.getStatus())) {
            entity.setStatus(SessionStatus.EDITING.getValue());
            sessionRepository.save(entity);
        }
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
