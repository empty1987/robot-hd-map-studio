package com.hdmapstudio.studioapi.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;

/**
 * ReleaseAgentClient 单元测试(M3-B Task 5)。
 *
 * <p>对齐 {@link com.hdmapstudio.studioapi.validation.MapWorkerClientTest} 的 MockRestServiceServer 模式:
 * RestClient.Builder 绑 mock server,不设超时 requestFactory(避免覆盖 mock)。
 * 验证:成功返回 true、traceId 透传、5xx/4xx/不可达返回 false(非抛异常,走超时兜底)。
 */
class ReleaseAgentClientTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final ReleaseAgentClient client = new ReleaseAgentClient(builder.baseUrl("http://release-agent").build());

    private DeploymentTriggerRequest sampleRequest() {
        // openapi-generator 只生成无参 + 全 required 构造器(previousStablePackageId 非 required,
        // 不进构造器),故用无参 + setter(对齐生产代码 DeploymentService 的构造方式)
        DeploymentTriggerRequest r = new DeploymentTriggerRequest();
        r.setDeploymentJobId(UUID.randomUUID());
        r.setMapPackageId(UUID.randomUUID());
        r.setManifestJson("{\"schemaVersion\":\"1.1\"}");
        r.setSignature("c2ln");
        r.setSigningKeyId("test");
        return r;
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void triggerDeploy_returnsTrueOnSuccess() {
        server.expect(requestTo("http://release-agent/deploy"))
                .andRespond(withSuccess().contentType(MediaType.APPLICATION_JSON));

        boolean result = client.triggerDeploy(sampleRequest());

        assertThat(result).isTrue();
    }

    @Test
    void triggerDeploy_propagatesTraceIdHeaderFromMdc() {
        MDC.put("traceId", "trace-deploy-1");
        server.expect(requestTo("http://release-agent/deploy"))
                .andExpect(header("X-Trace-Id", "trace-deploy-1"))
                .andRespond(withSuccess().contentType(MediaType.APPLICATION_JSON));

        client.triggerDeploy(sampleRequest());
    }

    @Test
    void triggerDeploy_returnsFalseOnServerError() {
        // release-agent 500 → 返回 false(不抛异常,工单留 DEPLOYING 走超时兜底,spec 7.3)
        server.expect(requestTo("http://release-agent/deploy"))
                .andRespond(withServerError().body("{\"code\":\"INTERNAL_ERROR\"}"));

        boolean result = client.triggerDeploy(sampleRequest());

        assertThat(result).isFalse();
    }

    @Test
    void triggerDeploy_returnsFalseOnBadRequest() {
        // release-agent 400(验签失败等)→ 返回 false
        server.expect(requestTo("http://release-agent/deploy"))
                .andRespond(withBadRequest().body("{\"code\":\"SIGNATURE_INVALID\"}"));

        boolean result = client.triggerDeploy(sampleRequest());

        assertThat(result).isFalse();
    }

    @Test
    void triggerDeploy_returnsFalseWhenUnreachable() {
        // release-agent 不可达 → ResourceAccessException(RestClientException 子类)→ 返回 false
        server.expect(requestTo("http://release-agent/deploy"))
                .andRespond(withException(new java.net.ConnectException("connection refused")));

        boolean result = client.triggerDeploy(sampleRequest());

        assertThat(result).isFalse();
    }
}
