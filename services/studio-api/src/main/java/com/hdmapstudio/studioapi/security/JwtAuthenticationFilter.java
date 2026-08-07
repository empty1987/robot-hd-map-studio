package com.hdmapstudio.studioapi.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * JWT 认证过滤器:从 Authorization: Bearer 头提取令牌并解析。
 *
 * <p>解析成功时把 roles 转成 Spring Security 的 {@code ROLE_*} 权限,
 * 注入 SecurityContext,使后续 {@code @PreAuthorize} 能按角色放行。
 * 解析失败时清空 SecurityContext,使请求进入后续的鉴权决策点,
 * 由 SecurityConfig 的 {@code anyRequest().authenticated()} 触发 401。
 *
 * <p>本过滤器不抛异常:任何 JWT 解析失败都被视为"无认证",
 * 交由 Spring Security 的标准未认证处理路径统一返回 401,
 * 避免在过滤器层抛异常导致 GlobalExceptionHandler 与 Spring Security 的
 * AuthenticationException 处理路径竞争。
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtService jwtService;

    // 构造器注入:便于测试替身注入,且字段保持 final 不可变
    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            try {
                JwtService.ParsedToken parsed = jwtService.parse(header.substring(7));
                List<SimpleGrantedAuthority> authorities = parsed.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList();
                var authentication = new UsernamePasswordAuthenticationToken(
                        parsed.subject(), null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (RuntimeException ex) {
                // 令牌无效:清空上下文,让后续鉴权决策点返回 401
                // 仅 debug 级别记录原因(不含令牌原文),便于本地排查又不产生噪声
                log.debug("JWT 解析失败", ex);
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }
}
