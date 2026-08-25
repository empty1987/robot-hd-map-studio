package com.hdmapstudio.studioapi.deployment;

import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Java 侧调用 release-agent 的 HTTP 客户端(M3-B 新建)。
 *
 * <p>对齐 {@link com.hdmapstudio.studioapi.validation.MapWorkerClient} 的模式:
 * traceId 透传(X-Trace-Id 头,取自 MDC)、注入式 RestClient。
 *
 * <p>关键语义:trigger 是"通知 release-agent 开始工作"。release-agent 异步完成验签/安装/调网关后,
 * 经独立 HTTP 回调(POST /gateway/deployment-receipts)回传回执。故本方法为 fire-and-forget 语义——
 * release-agent 不可达/超时/返回非 2xx 时,不向上抛异常,而是返回 false,让工单停留在 DEPLOYING,
 * 由 {@link DeploymentScheduler} 超时扫描(spec 7.3,60s)兜底判 FAILED。
 * 这样避免 trigger 的瞬时网络抖动直接判失败,与超时兜底策略一致。
 */
@Component
public class ReleaseAgentClient {

    private static final Logger log = LoggerFactory.getLogger(ReleaseAgentClient.class);

    private final RestClient restClient;

    public ReleaseAgentClient(RestClient releaseAgentRestClient) {
        this.restClient = releaseAgentRestClient;
    }

    /**
     * 通知 release-agent 执行发布。
     *
     * @param request 含 manifestJson/signature/signingKeyId 的触发请求(验签输入)
     * @return true=release-agent 接受请求(2xx);false=不可达/超时/非 2xx,工单将留 DEPLOYING 走超时兜底
     */
    public boolean triggerDeploy(DeploymentTriggerRequest request) {
        String traceId = MDC.get("traceId");
        String header = (traceId == null || traceId.isBlank())
                ? UUID.randomUUID().toString() : traceId;
        try {
            restClient.post()
                    .uri("/deploy")
                    .header("X-Trace-Id", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            // release-agent 不可达/超时/返回非 2xx:不向上抛,返回 false,工单留 DEPLOYING 走超时兜底
            log.warn("release-agent trigger 失败,工单将留 DEPLOYING 走超时兜底 traceId={} jobId={}",
                    header, request.getDeploymentJobId(), e);
            return false;
        }
    }
}
