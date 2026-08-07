package com.hdmapstudio.studioapi.support;

import com.hdmapstudio.studioapi.security.JwtService;
import java.util.Set;

/**
 * JWT 测试辅助:在测试里用一行代码签发一个有效令牌。
 *
 * <p>把 JwtService 的调用包装成可变参数形式,便于在 MockMvc 测试里
 * 直接拼到 Authorization 头,避免每个测试都重复构造 Set&lt;String&gt;。
 */
public class JwtTestSupport {

    public static String tokenFor(JwtService jwtService, String subject, String... roles) {
        return jwtService.issue(subject, Set.of(roles));
    }
}
