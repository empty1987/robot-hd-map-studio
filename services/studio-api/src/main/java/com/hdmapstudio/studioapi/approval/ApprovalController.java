package com.hdmapstudio.studioapi.approval;

import com.hdmapstudio.studioapi.contracts.ApprovalDecision;
import com.hdmapstudio.studioapi.contracts.ApprovalRequest;
import com.hdmapstudio.studioapi.contracts.ApprovalSummary;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ApprovalModule HTTP 端点(M3-A)。
 *
 * <p>两个端点都只对 DEPLOYMENT_MANAGER 开放(摘要另开放 SYSTEM_WORKER):
 * 蓝图权限矩阵中"批准发布/回滚"仅该角色为"是";摘要是审批决策面板,
 * 非编辑辅助信息,不对 MAP_EDITOR/MAP_REVIEWER 开放。
 *
 * <p>身份取值方式遵循既有 {@code JwtAuthenticationFilter}:该过滤器把 JWT subject
 * 作为 {@code UsernamePasswordAuthenticationToken} 的 principal 注入 SecurityContext,
 * 故此处用 {@code @AuthenticationPrincipal String} 直接拿到 subject,
 * 不引入 Spring Security OAuth2 的 {@code Jwt} 类型(项目未使用该机制)。
 */
@RestController
@RequestMapping("/api/v1")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    /** APP 审批决策面板数据:聚合计数 + 哈希链 + 门禁结论,不含逐条 issue。 */
    @GetMapping("/map-packages/{mapPackageId}/approval-summary")
    @PreAuthorize("hasAnyRole('DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ApprovalSummary getSummary(@PathVariable UUID mapPackageId) {
        return approvalService.getSummary(mapPackageId);
    }

    /** 批准或拒绝候选包。批准时产出 Ed25519 已签名的发布授权。 */
    @PostMapping("/map-packages/{mapPackageId}/approval")
    @PreAuthorize("hasRole('DEPLOYMENT_MANAGER')")
    public ApprovalDecision decide(
            @PathVariable UUID mapPackageId,
            @RequestBody ApprovalRequest request,
            @AuthenticationPrincipal String subject) {
        return approvalService.decide(mapPackageId, request, subject);
    }
}
