package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class MapWorkerClientTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    // 不设超时 requestFactory:MockRestServiceServer 已绑入 builder 的 requestFactory,
    // 若再 .requestFactory(...) 会覆盖 mock。生产超时在 MapWorkerConfig 配,单测不验超时(避免 flaky)。
    private final MapWorkerClient client = new MapWorkerClient(builder.baseUrl("http://map-worker").build());

    private MapWorkerRequest sampleRequest() {
        var meta = new MapWorkerRequest.PointCloudMeta(
                4547, new MapWorkerRequest.Origin(0, 0, 0), "abc123",
                new MapWorkerRequest.BoundingBox(-100, -100, 0, 100, 100, 50));
        return new MapWorkerRequest(UUID.randomUUID(), "{}", meta);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void validate_returnsResponseOnSuccess() {
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withSuccess(
                        "{\"issues\":[],\"summary\":{\"blockingCount\":0,\"warningCount\":0,\"byLayer\":{\"INPUT\":0,\"GEO\":0,\"TOPO\":0,\"BIZ\":0}}}",
                        MediaType.APPLICATION_JSON));

        MapWorkerResponse resp = client.validate(sampleRequest());

        assertThat(resp.issues()).isEmpty();
        assertThat(resp.summary().blockingCount()).isZero();
    }

    @Test
    void validate_propagatesTraceIdHeaderFromMdc() {
        MDC.put("traceId", "trace-xyz");
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andExpect(header("X-Trace-Id", "trace-xyz"))  // 透传(约束 10)
                .andRespond(withSuccess(
                        "{\"issues\":[],\"summary\":{\"blockingCount\":0,\"warningCount\":0,\"byLayer\":{\"INPUT\":0,\"GEO\":0,\"TOPO\":0,\"BIZ\":0}}}",
                        MediaType.APPLICATION_JSON));
        client.validate(sampleRequest());
    }

    @Test
    void validate_mapsServerErrorToCallException() {
        // worker 500 → MapWorkerCallException(→ 终态 FAILED,约束 6)
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withServerError().body("{\"code\":\"INTERNAL_ERROR\"}"));
        assertThatThrownBy(() -> client.validate(sampleRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }

    @Test
    void validate_mapsBadRequestToCallException() {
        // worker 400(快照解析失败)→ MapWorkerCallException(→ FAILED)
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withBadRequest().body("{\"code\":\"BAD_SNAPSHOT\"}"));
        assertThatThrownBy(() -> client.validate(sampleRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }

    @Test
    void validate_mapsMalformedBodyToCallException() {
        // M2 清理守卫:worker 返回 2xx 但 featureId 非 UUID → Jackson 反序列化失败
        // → 应转译为 MapWorkerCallException(→ 终态 FAILED,不静默逃逸到上层 catch(Exception))
        server.expect(requestTo("http://map-worker/internal/validate"))
                .andRespond(withSuccess(
                        "{\"issues\":[{\"code\":\"TOPO-201\",\"severity\":\"BLOCKING\","
                        + "\"message\":\"断连\",\"featureId\":\"not-a-uuid\","
                        + "\"anchor\":{\"x\":1,\"y\":2,\"z\":3}}],"
                        + "\"summary\":{\"blockingCount\":1,\"warningCount\":0,\"byLayer\":{\"TOPO\":1}}}",
                        MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.validate(sampleRequest()))
                .isInstanceOf(MapWorkerCallException.class);
    }
}
