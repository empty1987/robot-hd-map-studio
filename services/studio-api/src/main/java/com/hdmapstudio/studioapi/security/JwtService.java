package com.hdmapstudio.studioapi.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.security.Key;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * JWT 签发与解析服务(M0 鉴权基线)。
 *
 * <p>M0 阶段使用对称密钥(HMAC-SHA)签发本地开发与集成测试令牌,
 * 由 {@link DevTokenController} 在 dev/test profile 下调用。
 * 生产环境需替换为真实 IdP/OAuth2(见 DevTokenController 的 TODO(M3))。
 *
 * <p>解析出的 {@link ParsedToken} 是不可变 record,
 * 供 {@link JwtAuthenticationFilter} 构造 Spring Security Authentication。
 */
@Service
public class JwtService {

    private final Key key;
    private final String issuer;

    public JwtService(
            @Value("${jwt.secret}") String secret, @Value("${jwt.issuer}") String issuer) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes());
        this.issuer = issuer;
    }

    /**
     * 签发 JWT,subject 为用户标识,roles 作为自定义 claim 写入。
     * 有效期 8 小时,覆盖单班次编辑会话时长。
     */
    public String issue(String subject, Set<String> roles) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject)
                .issuer(issuer)
                .claim("roles", roles)
                .issuedAt(java.util.Date.from(now))
                .expiration(java.util.Date.from(now.plus(Duration.ofHours(8))))
                .signWith(key)
                .compact();
    }

    /**
     * 解析并校验 JWT 签名/有效期,返回不可变 {@link ParsedToken}。
     * 解析失败时由调用方({@link JwtAuthenticationFilter})捕获 RuntimeException
     * 并清空 SecurityContext,确保无效令牌不会留下任何残留认证状态。
     */
    public ParsedToken parse(String token) {
        Claims claims = Jwts.parser().verifyWith((javax.crypto.SecretKey) key).build()
                .parseSignedClaims(token).getPayload();
        @SuppressWarnings("unchecked")
        List<String> roles = claims.get("roles", List.class);
        return new ParsedToken(
                claims.getSubject(),
                roles == null ? Set.of() : roles.stream().collect(Collectors.toSet()));
    }

    /** 解析结果载体:不可变 record,字段一旦构造即不可修改。 */
    public record ParsedToken(String subject, Set<String> roles) {}
}
