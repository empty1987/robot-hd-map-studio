package com.hdmapstudio.studioapi.deployment;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * release-agent HTTP 客户端配置(M3-B 新建)。
 *
 * <p>对齐 {@link com.hdmapstudio.studioapi.validation.MapWorkerConfig} 的模式:
 * base-url + 超时从 application.yml 注入,经 RestClient.Builder 构造注入式 RestClient。
 * 本项目锁定 Spring Boot 3.3.4,使用 3.3.x 对等 API(非 3.4+ 的 ClientHttpRequestFactoryBuilder)。
 */
@Configuration
public class ReleaseAgentConfig {

    @Bean
    public RestClient releaseAgentRestClient(
            RestClient.Builder builder,
            @Value("${release-agent.base-url:http://release-agent:8081}") String baseUrl,
            @Value("${release-agent.timeout-ms:30000}") long timeoutMs) {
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
