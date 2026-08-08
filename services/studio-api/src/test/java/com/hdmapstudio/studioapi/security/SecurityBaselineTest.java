package com.hdmapstudio.studioapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * M0 鉴权基线测试。
 *
 * <p>验证两点:(1) actuator/health 是公开端点且响应携带 X-Trace-Id,
 * 证明 TraceIdFilter 在 SecurityFilterChain 之前生效;
 * (2) 受保护端点在无令牌时返回 401,且响应体是 contracts ApiError JSON
 * (code=UNAUTHORIZED, traceId 非空),证明 SecurityConfig 的 authenticationEntryPoint
 * 已正确接管 401 响应,与 TraceIdFilter 协同产出可追溯的错误响应。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SecurityBaselineTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthEndpointIsPublicAndCarriesTraceId() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"));
    }

    @Test
    void protectedEndpointWithoutTokenReturns401() throws Exception {
        // 指向 Task 3 落地的真实受保护端点:未携带令牌时,
        // SecurityConfig.authenticationEntryPoint 应返回 401 + ApiError(UNAUTHORIZED)。
        mockMvc.perform(get("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }
}
