package com.hdmapstudio.releaseagent.deploy;

import com.hdmapstudio.studioapi.contracts.DeploymentReceiptRequest;
import com.hdmapstudio.studioapi.contracts.DeploymentResult;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 发布回执回传(M3-B Task 9)。
 *
 * <p>HTTP 回调 studio-api {@code POST /api/v1/gateway/deployment-receipts}(ROBOT_GATEWAY 端点)。
 * 携带静态 ROBOT_GATEWAY 令牌(配置 hdmap.studio-api.receipt-token,生产由外部预签发注入)。
 *
 * <p>fire-and-forget 语义:回传失败只告警,不阻断 release-agent(工单侧超时兜底会判 FAILED)。
 */
@Component
public class ReceiptReporter {

    private static final Logger log = LoggerFactory.getLogger(ReceiptReporter.class);

    private final RestClient restClient;
    private final String token;

    public ReceiptReporter(
            RestClient studioApiRestClient,
            @Value("${hdmap.studio-api.receipt-token:}") String token) {
        this.restClient = studioApiRestClient;
        this.token = token;
    }

    /**
     * 回传回执。
     *
     * @param jobId   发布工单 ID
     * @param result  执行结果
     * @param payload 附加审计负载(可为空)
     */
    public void report(UUID jobId, DeploymentResult result, Map<String, Object> payload) {
        var req = new DeploymentReceiptRequest();
        req.setDeploymentJobId(jobId);
        req.setResult(result);
        req.setPayload(payload);
        try {
            restClient.post()
                    .uri("/api/v1/gateway/deployment-receipts")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(req)
                    .retrieve()
                    .toBodilessEntity();
            log.info("回执回传成功 jobId={} result={}", jobId, result);
        } catch (Exception e) {
            // 回传失败告警,不抛出:工单侧超时兜底(DeploymentScheduler)会判 FAILED
            log.warn("回执回传失败 jobId={} result={}", jobId, result, e);
        }
    }
}
