package com.hdmapstudio.studioapi.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * TraceId 过滤器:为每个请求生成或继承一个 traceId。
 *
 * <p>优先读取请求头 {@code X-Trace-Id};缺失或为空时生成随机 UUID。
 * traceId 同时写入响应头与 SLF4J MDC(键名 {@value #MDC_KEY}),
 * 使下游日志、{@link GlobalExceptionHandler} 生成的 {@code ApiError.traceId}
 * 与客户端回执三方一致,形成端到端可追溯链路。
 *
 * <p>过滤器的 {@code @Order(Ordered.HIGHEST_PRECEDENCE)} 确保它在 Spring Security 的
 * SecurityFilterChain(默认 order 为 -100)之前执行,
 * 即使请求被后续过滤器拒绝(401/403),MDC 也已被填充,
 * 异常响应能携带 traceId,满足 contracts ApiError 的 traceId 非空约束。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(TRACE_ID_HEADER);
        String traceId = (incoming == null || incoming.isBlank())
                ? UUID.randomUUID().toString()
                : incoming;
        MDC.put(MDC_KEY, traceId);
        response.setHeader(TRACE_ID_HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            // 无论请求成功或抛异常,都要清理 MDC,避免线程复用导致 traceId 串扰
            MDC.remove(MDC_KEY);
        }
    }
}
