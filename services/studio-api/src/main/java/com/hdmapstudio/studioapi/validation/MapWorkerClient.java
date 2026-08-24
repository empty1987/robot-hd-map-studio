package com.hdmapstudio.studioapi.validation;

import java.util.UUID;
import org.slf4j.MDC;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Java 侧同步调用 map-worker 的 HTTP 客户端(M2-2 新建,无先例)。
 *
 * <p>约束 10(traceId 透传):从 {@link org.slf4j.MDC} 取 traceId(TraceIdFilter 已写入)
 * 作为 X-Trace-Id 请求头发出;缺失则生成,保证 worker 端日志可关联。
 * <p>约束 6(FAILED 语义):4xx/5xx/超时/不可达一律抛 {@link MapWorkerCallException},
 * 由 ValidationService 映射为 ValidationRun.status=FAILED。
 */
@Component
public class MapWorkerClient {

    private static final Logger log = LoggerFactory.getLogger(MapWorkerClient.class);

    private final RestClient restClient;

    public MapWorkerClient(RestClient mapWorkerRestClient) {
        this.restClient = mapWorkerRestClient;
    }

    public MapWorkerResponse validate(MapWorkerRequest request) {
        String traceId = MDC.get("traceId");
        String header = (traceId == null || traceId.isBlank())
                ? UUID.randomUUID().toString() : traceId;
        try {
            return restClient.post()
                    .uri("/internal/validate")
                    .header("X-Trace-Id", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(MapWorkerResponse.class);
        } catch (HttpServerErrorException | HttpClientErrorException e) {
            // worker 返回非 2xx(系统故障:快照解析失败/worker 内部异常)
            log.warn("map-worker 返回非 2xx traceId={} status={}", header, e.getStatusCode());
            throw new MapWorkerCallException("map-worker 返回 " + e.getStatusCode(), e);
        } catch (ResourceAccessException e) {
            // 连接失败/超时/不可达
            log.warn("map-worker 不可达或超时 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 不可达或超时", e);
        } catch (RestClientException e) {
            // 反序列化失败(worker 返回 2xx 但 body 畸形,如 featureId 非 UUID)
            // DefaultRestClient.readWithMessageConverters 把 Jackson 的 HttpMessageNotReadableException
            // 包成 RestClientException 抛出 → 此处显式转译为 MapWorkerCallException(→ 终态 FAILED)
            // M2 清理:使"畸形响应→FAILED"走显式转译,而非依赖 ValidationService 第三层 catch(Exception)
            log.warn("map-worker 响应反序列化失败 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 响应不可读", e);
        }
    }

    /** 同步调用 map-worker /internal/build,产出候选包所需的 .osm 与哈希。 */
    public BuildResponse build(BuildRequest request) {
        String traceId = MDC.get("traceId");
        String header = (traceId == null || traceId.isBlank())
                ? UUID.randomUUID().toString() : traceId;
        try {
            return restClient.post()
                    .uri("/internal/build")
                    .header("X-Trace-Id", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(BuildResponse.class);
        } catch (HttpServerErrorException | HttpClientErrorException e) {
            // worker 构建返回非 2xx(系统故障:osm 生成失败/worker 内部异常)
            log.warn("map-worker 构建调用返回非 2xx traceId={} status={}", header, e.getStatusCode());
            throw new MapWorkerCallException("map-worker 构建调用返回 " + e.getStatusCode(), e);
        } catch (ResourceAccessException e) {
            // 连接失败/超时/不可达
            log.warn("map-worker 构建调用不可达或超时 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 构建调用不可达或超时", e);
        } catch (RestClientException e) {
            // 反序列化失败(worker 返回 2xx 但 body 畸形,如 featureId 非 UUID)
            log.warn("map-worker 构建响应反序列化失败 traceId={}", header, e);
            throw new MapWorkerCallException("map-worker 构建响应不可读", e);
        }
    }
}
