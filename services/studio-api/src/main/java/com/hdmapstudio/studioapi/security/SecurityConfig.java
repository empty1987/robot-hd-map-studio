package com.hdmapstudio.studioapi.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.TraceIdFilter;
import com.hdmapstudio.studioapi.contracts.ApiError;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Spring Security 配置(M0 鉴权基线)。
 *
 * <p>无状态(JWT)会话:关闭 CSRF(无 cookie 会话),禁用会话存储,
 * 所有请求默认要求认证,仅放行 actuator 健康检查与 dev 令牌签发端点。
 * 在 UsernamePasswordAuthenticationFilter 之前插入 JwtAuthenticationFilter,
 * 使后续 {@code @PreAuthorize} 能读到令牌解析出的角色权限。
 *
 * <p>异常处理:配置 authenticationEntryPoint 与 accessDeniedHandler,
 * 使 SecurityFilterChain 内产生的 401/403 响应体符合 contracts ApiError 契约
 * (code/message/traceId),而非 Spring Security 默认的空体或 HTML。
 * traceId 取自 {@link TraceIdFilter} 写入的 MDC(该过滤器以最高优先级运行,
 * 保证在 SecurityFilterChain 之前已填充)。
 */
@Configuration
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final ObjectMapper objectMapper;

    // 构造器注入:过滤器与 ObjectMapper 单例由 Spring 解析,字段保持 final
    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter, ObjectMapper objectMapper) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers("/actuator/health", "/api/v1/dev/tokens")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(this::onAuthenticationFailure)
                                        .accessDeniedHandler(this::onAccessDenied))
                .addFilterBefore(
                        jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** 未认证访问受保护端点:写 401 + ApiError(UNAUTHORIZED) JSON 到响应。 */
    private void onAuthenticationFailure(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        writeApiError(response, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "缺少或无效的身份令牌");
    }

    /** 已认证但角色不足(过滤器链层):写 403 + ApiError(FORBIDDEN) JSON 到响应。 */
    private void onAccessDenied(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException ex)
            throws IOException {
        writeApiError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "角色无权限执行该操作");
    }

    /** 构造 contracts ApiError 并序列化为 JSON 写入响应体。traceId 取自 MDC。 */
    private void writeApiError(
            HttpServletResponse response, HttpStatus status, ErrorCode code, String message)
            throws IOException {
        ApiError error = new ApiError();
        error.setCode(code);
        error.setMessage(message);
        error.setTraceId(MDC.get(TraceIdFilter.MDC_KEY));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(error));
    }
}
