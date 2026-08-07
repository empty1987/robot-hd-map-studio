package com.hdmapstudio.studioapi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/**
 * studio-api 启动类。
 *
 * <p>排除 {@link UserDetailsServiceAutoConfiguration}:M0 鉴权基线使用纯 JWT 无状态认证,
 * 不依赖 Spring Security 的内存 UserDetailsService。若不排除,Spring Boot 自动配置
 * 会打印一行随机密码日志,对生产日志造成噪声且与实际鉴权方式无关。
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class StudioApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(StudioApiApplication.class, args);
    }
}
