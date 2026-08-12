package com.hdmapstudio.studioapi.revision;

import com.hdmapstudio.studioapi.contracts.AcquireLockResponse;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsRequest;
import com.hdmapstudio.studioapi.contracts.SubmitOperationsResponse;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * RevisionModule HTTP 端点(M1-1)。
 *
 * <p>编辑相关端点统一要求 MAP_EDITOR 角色——M1 阶段"单人直接 3D 编辑"只有
 * 这一个角色能写草稿,MAP_REVIEWER/DEPLOYMENT_MANAGER/SYSTEM_WORKER 均无
 * 写权限(与 M0 GatewayModule/SessionModule 的角色矩阵一致,见蓝图 7.1)。
 */
@RestController
@RequestMapping("/api/v1")
public class RevisionController {

    private final RevisionService revisionService;

    public RevisionController(RevisionService revisionService) {
        this.revisionService = revisionService;
    }

    /** 获取或续期编辑锁。actorSubject 取自 JWT subject(JwtAuthenticationFilter 注入)。 */
    @PostMapping("/map-sessions/{sessionId}/revision/lock")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public AcquireLockResponse acquireOrRenewLock(
            @PathVariable UUID sessionId, Authentication authentication) {
        return revisionService.acquireOrRenewLock(sessionId, authentication.getName());
    }

    /** 释放编辑锁。 */
    @DeleteMapping("/map-revisions/{revisionId}/lock")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public ResponseEntity<Void> releaseLock(
            @PathVariable UUID revisionId, @RequestHeader("X-Lock-Token") UUID lockToken) {
        revisionService.releaseLock(revisionId, lockToken);
        return ResponseEntity.noContent().build();
    }

    /** 幂等提交一批编辑操作。 */
    @PostMapping("/map-revisions/{revisionId}/operations")
    @PreAuthorize("hasRole('MAP_EDITOR')")
    public SubmitOperationsResponse submitOperations(
            @PathVariable UUID revisionId,
            @RequestHeader("X-Lock-Token") UUID lockToken,
            @jakarta.validation.Valid @RequestBody SubmitOperationsRequest request,
            Authentication authentication) {
        return revisionService.submitOperations(
                revisionId,
                lockToken,
                request.getExpectedVersion(),
                authentication.getName(),
                request.getOperations());
    }

    /** 读取草稿详情。 */
    @GetMapping("/map-revisions/{revisionId}")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public com.hdmapstudio.studioapi.contracts.MapRevision getRevision(
            @PathVariable UUID revisionId) {
        return revisionService.getRevisionOrThrow(revisionId);
    }
}
