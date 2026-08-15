package com.hdmapstudio.studioapi.security;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * 跨域配置(M0-5 端到端联调发现并修复)。
 *
 * <p>studio-web(Vite dev server,默认 5173 端口)与 studio-api(默认 8080 端口)
 * 是两个不同源,浏览器发起的每一次 fetch 都是跨域请求。之前 SecurityConfig 从未
 * 配置过 CORS,浏览器会静默拦截所有响应(不会到达 fetch 的 catch 之外,只表现为
 * 泛化的网络错误)——这个缺口一直存在,只是在此之前从未有人对着真实全栈跑通过
 * 浏览器里的会话查看器,所以没有被发现。
 *
 * <p>放行 GET/POST/DELETE:M1 阶段前端引入了直接 3D 编辑写接口(加锁、释放锁、
 * 提交编辑操作批次等),浏览器会先对这些非简单请求发起 CORS 预检(preflight)。
 * 暂不放行 PUT/PATCH——当前前端未使用,按 YAGNI 原则不预先放开。允许的源通过
 * {@code CORS_ALLOWED_ORIGINS}(逗号分隔)配置,默认只包含 studio-web 官方文档的
 * dev server 地址。
 */
@Configuration
public class CorsConfig {

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${cors.allowed-origins}") String allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "DELETE"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}
