package com.hdmapstudio.studioapi.deployment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.CreateDeploymentJobRequest;
import com.hdmapstudio.studioapi.contracts.DeploymentJob;
import com.hdmapstudio.studioapi.contracts.DeploymentReceiptRequest;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GatewayModule HTTP 端点(M3-B Task 7)。
 *
 * <p>三个端点(对齐 OpenAPI 契约):
 * <ul>
 *   <li>POST /deployment-jobs —— DEPLOYMENT_MANAGER 建单并触发发布;</li>
 *   <li>GET /deployment-jobs/{id} —— DEPLOYMENT_MANAGER/SYSTEM_WORKER 查工单状态;</li>
 *   <li>POST /gateway/deployment-receipts —— ROBOT_GATEWAY 回传发布回执(幂等)。</li>
 * </ul>
 *
 * <p>身份取值方式遵循 {@link com.hdmapstudio.studioapi.approval.ApprovalController}:
 * JwtAuthenticationFilter 把 JWT subject 作为 principal 注入 SecurityContext,
 * 用 {@code @AuthenticationPrincipal String} 拿到操作者主体(审计用)。
 */
@RestController
@RequestMapping("/api/v1")
public class DeploymentController {

    private static final Logger log = LoggerFactory.getLogger(DeploymentController.class);

    private final DeploymentService deploymentService;
    private final ObjectMapper objectMapper;

    public DeploymentController(DeploymentService deploymentService, ObjectMapper objectMapper) {
        this.deploymentService = deploymentService;
        this.objectMapper = objectMapper;
    }

    /** 建单并触发发布(四道门禁 + 幂等建单 + trigger release-agent)。 */
    @PostMapping("/deployment-jobs")
    @PreAuthorize("hasRole('DEPLOYMENT_MANAGER')")
    public DeploymentJob createDeploymentJob(
            @RequestBody CreateDeploymentJobRequest request,
            @AuthenticationPrincipal String subject) {
        return deploymentService.createJob(request.getMapPackageId(), subject);
    }

    /** 查工单状态(发布流程追踪)。 */
    @GetMapping("/deployment-jobs/{deploymentJobId}")
    @PreAuthorize("hasAnyRole('DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public DeploymentJob getDeploymentJob(@PathVariable UUID deploymentJobId) {
        return deploymentService.getJob(deploymentJobId);
    }

    /**
     * 接收发布回执(ROBOT_GATEWAY 回传,幂等)。
     *
     * <p>payload(Map)序列化为 JSON 落 receipt_payload(审计原文)。序列化失败不阻断
     * 回执处理——回执本身是结果信号,payload 只是审计附加,失败时落 null 并告警。
     */
    @PostMapping("/gateway/deployment-receipts")
    @PreAuthorize("hasRole('ROBOT_GATEWAY')")
    public DeploymentJob reportReceipt(@RequestBody DeploymentReceiptRequest request) {
        String payloadJson = serializePayload(request.getPayload());
        deploymentService.processReceipt(
                request.getDeploymentJobId(), request.getResult(), payloadJson);
        return deploymentService.getJob(request.getDeploymentJobId());
    }

    /** payload Map → JSON 字符串(审计原文)。失败落 null 并告警,不阻断回执处理。 */
    private String serializePayload(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            // payload 是审计附加,序列化失败不阻断回执处理(回执本身是结果信号)
            log.warn("回执 payload 序列化失败,落 null", e);
            return null;
        }
    }
}
