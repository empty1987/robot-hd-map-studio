package com.hdmapstudio.studioapi.validation;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * map-worker HTTP 客户端配置(base-url + 超时,从 application.yml 注入)。
 *
 * <p>注:brief 原文使用 Spring Boot 3.4+ 的 {@code ClientHttpRequestFactoryBuilder.detect().build(settings)}
 * 与 {@code ClientHttpRequestFactorySettings.defaults()},但本项目锁定 3.3.4,该 API 尚不存在。
 * 忠实 brief 意图(为 RestClient 配置 connect/read 超时),改用 3.3.x 对等 API:
 * {@link ClientHttpRequestFactorySettings#DEFAULTS} + {@link ClientHttpRequestFactories#get}。
 */
@Configuration
public class MapWorkerConfig {

    @Bean
    public RestClient mapWorkerRestClient(
            RestClient.Builder builder,
            @Value("${map-worker.base-url}") String baseUrl,
            @Value("${map-worker.timeout-ms:30000}") long timeoutMs) {
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(Duration.ofMillis(timeoutMs))
                .withReadTimeout(Duration.ofMillis(timeoutMs));
        ClientHttpRequestFactory requestFactory =
                ClientHttpRequestFactories.get(ClientHttpRequestFactory.class, settings);
        return builder
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }
}
