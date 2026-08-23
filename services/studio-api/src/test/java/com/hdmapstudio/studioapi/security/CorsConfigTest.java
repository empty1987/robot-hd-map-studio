package com.hdmapstudio.studioapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * CORS 回归测试(M0-5 端到端联调发现并修复,见 {@link CorsConfig})。
 *
 * <p>studio-web dev server(默认 http://localhost:5173)与 studio-api 是不同源,
 * 之前完全没有 CORS 配置,浏览器会静默拦截所有跨域响应——这个缺口存在了整个
 * M0-2/M0-3 阶段,直到 M0-5 第一次真实对着全栈打开浏览器才被发现。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class CorsConfigTest {

    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;

    @Test
    void preflightRequestFromAllowedOriginIsPermittedWithoutAuthentication() throws Exception {
        // 预检请求不带 Authorization 头,必须在到达鉴权过滤器之前就被 CORS 放行,
        // 否则浏览器发起的真实请求永远不会被发送。
        mockMvc.perform(options("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111")
                        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN));
    }

    @Test
    void preflightRequestForWriteEndpointWithPostMethodIsPermitted() throws Exception {
        // M1 引入的编辑写接口(如加锁)是 POST 方法,浏览器发起真实请求前会先用
        // OPTIONS 预检 Access-Control-Request-Method: POST——回归 CorsConfig
        // 曾经只放行 GET 导致所有编辑写请求被浏览器静默拦截的 bug。
        mockMvc.perform(options("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111/revision/lock")
                        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN));
    }

    @Test
    void preflightRequestForFeatureOperationsWithLockTokenHeaderIsPermitted() throws Exception {
        // M1-3a 端到端测试发现:提交编辑操作批次(feature-operations)和释放锁端点
        // 都要求浏览器携带自定义请求头 X-Lock-Token。浏览器发起真实请求前的预检会带上
        // Access-Control-Request-Headers: x-lock-token(HTTP 头名不区分大小写),
        // 之前 CorsConfig 只放行了 Authorization/Content-Type,导致这个预检被拒绝,
        // 编辑操作批次永远发不出去——回归 CorsConfig 曾经遗漏 X-Lock-Token 的 bug。
        mockMvc.perform(options(
                                "/api/v1/map-revisions/11111111-1111-1111-1111-111111111111/feature-operations")
                        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-lock-token"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN))
                .andExpect(
                        header().string(
                                        HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                                        org.hamcrest.Matchers.containsStringIgnoringCase(
                                                "X-Lock-Token")));
    }

    @Test
    void actualResponseFromAllowedOriginCarriesAccessControlAllowOriginHeader() throws Exception {
        String token = JwtTestSupport.tokenFor(jwtService, "cors-check", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111")
                        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN));
    }

    @Test
    void requestFromDisallowedOriginHasNoAccessControlAllowOriginHeader() throws Exception {
        String token = JwtTestSupport.tokenFor(jwtService, "cors-check", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111")
                        .header(HttpHeaders.ORIGIN, "http://evil.example.com")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}
