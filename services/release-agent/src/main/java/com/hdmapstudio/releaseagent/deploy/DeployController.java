package com.hdmapstudio.releaseagent.deploy;

import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发布触发端点(M3-B Task 9)。
 *
 * <p>studio-api 的 ReleaseAgentClient 调本端点 {@code POST /deploy} 触发发布。
 * fire-and-forget:返回 202 Accepted,编排结果通过 {@link ReceiptReporter} 异步回传。
 *
 * <p>traceId 透传:studio-api 侧 ReleaseAgentClient 传 X-Trace-Id 头,此处接收(当前仅日志,
 * 不接入 MDC,保持无状态执行器简洁)。
 */
@RestController
public class DeployController {

    private static final Logger log = LoggerFactory.getLogger(DeployController.class);

    private final DeployService deployService;

    public DeployController(DeployService deployService) {
        this.deployService = deployService;
    }

    @PostMapping("/deploy")
    public ResponseEntity<Void> deploy(
            @RequestBody DeploymentTriggerRequest request,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        log.info("收到发布触发 jobId={} mapPackageId={} traceId={}",
                request.getDeploymentJobId(), request.getMapPackageId(), traceId);
        deployService.deploy(request);
        return ResponseEntity.accepted().build();
    }
}
