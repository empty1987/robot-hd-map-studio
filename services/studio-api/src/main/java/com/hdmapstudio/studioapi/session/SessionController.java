package com.hdmapstudio.studioapi.session;

import com.hdmapstudio.studioapi.contracts.CreateMapProjectRequest;
import com.hdmapstudio.studioapi.contracts.CreateMapSessionRequest;
import com.hdmapstudio.studioapi.contracts.MapProject;
import com.hdmapstudio.studioapi.contracts.MapSession;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话模块 HTTP 端点(M0)。
 *
 * <p>三个端点:
 * <ul>
 *   <li>POST /api/v1/map-projects —— 创建项目,需 SYSTEM_WORKER 角色;</li>
 *   <li>POST /api/v1/map-projects/{projectId}/sessions —— 在项目下创建会话,需 SYSTEM_WORKER;</li>
 *   <li>GET /api/v1/map-sessions/{sessionId} —— 读取会话,需 MAP_EDITOR/MAP_REVIEWER/DEPLOYMENT_MANAGER/SYSTEM_WORKER 任一角色。</li>
 * </ul>
 *
 * <p>角色不足时由 Spring Security 在 {@code @PreAuthorize} 处拒绝,返回 403 + ApiError(FORBIDDEN);
 * 未携带令牌返回 401 + ApiError(UNAUTHORIZED),均由 SecurityConfig 的异常处理器统一序列化。
 */
@RestController
@RequestMapping("/api/v1")
public class SessionController {

    private final SessionService sessionService;

    // 构造器注入:服务单例由 Spring 解析,字段保持 final
    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** 创建地图项目。 */
    @PostMapping("/map-projects")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public ResponseEntity<MapProject> createProject(
            @Valid @RequestBody CreateMapProjectRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessionService.createProject(request));
    }

    /** 在指定项目下创建地图会话。请求体可空(无 createdBy 时传空 body)。 */
    @PostMapping("/map-projects/{projectId}/sessions")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public ResponseEntity<MapSession> createSession(
            @PathVariable UUID projectId,
            @RequestBody(required = false) CreateMapSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(sessionService.createSession(projectId, request));
    }

    /** 按 ID 读取地图会话。 */
    @GetMapping("/map-sessions/{sessionId}")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapSession getSession(@PathVariable UUID sessionId) {
        return sessionService.getSessionOrThrow(sessionId);
    }
}
