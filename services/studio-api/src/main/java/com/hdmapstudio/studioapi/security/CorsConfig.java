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
 *
 * <p>放行请求头额外包含 {@code X-Lock-Token}:按 M1-1 {@code RevisionModule}
 * 的既有约定,编辑锁令牌不放在 Authorization 里,而是通过这个自定义请求头传递
 * (见 {@code feature-operations} 提交端点和释放锁端点)。浏览器发起带自定义
 * 头的跨域请求时,预检请求的 {@code Access-Control-Request-Headers} 会包含它,
 * 后端若不在 {@code Access-Control-Allow-Headers} 里显式放行,浏览器会直接拒绝
 * 该跨域请求——这是继 M0-5 CORS 方法缺口(commit 7b3c9e1)之后同一根因类别的
 * 第二处缺口,由 M1-3a 端到端测试对着真实浏览器跑通 WAYPOINT 编辑流程时发现。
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
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Lock-Token"));
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}
