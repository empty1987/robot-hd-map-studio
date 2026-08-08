package com.hdmapstudio.studioapi.security;

import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// TODO(M3): 替换为真实 IdP/OAuth2 集成。当前仅用于 M0 本地开发与集成测试签发 fixture 令牌,
// 生产 profile(未列入 dev/test)下本控制器不会被注册,请求会 404。
/**
 * 开发期 JWT 签发端点(仅 dev/test profile 注册)。
 *
 * <p>给集成测试与本地开发提供"用任意 subject + roles 换取一个有效 JWT"的能力,
 * 避免在测试夹具里手算 HMAC 签名。生产环境不会加载此控制器
 * (Spring 在非 dev/test profile 下会跳过注册),请求落到 404,
 * 真实令牌须由 M3 阶段引入的 IdP 签发。
 */
@RestController
@Profile({"dev", "test"})
public class DevTokenController {

    private final JwtService jwtService;

    public DevTokenController(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @PostMapping("/api/v1/dev/tokens")
    public TokenResponse issueToken(@RequestBody TokenRequest request) {
        String token = jwtService.issue(request.subject(), Set.copyOf(request.roles()));
        return new TokenResponse(token);
    }

    /** 签发请求体:subject 为用户标识,roles 为角色字符串列表。 */
    public record TokenRequest(String subject, java.util.List<String> roles) {}

    /** 签发响应体:仅含一个字段 token。 */
    public record TokenResponse(String token) {}
}
