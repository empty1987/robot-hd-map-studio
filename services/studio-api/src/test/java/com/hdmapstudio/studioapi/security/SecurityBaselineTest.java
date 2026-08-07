package com.hdmapstudio.studioapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Disabled;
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
 * (2) 受保护端点在无令牌时返回 401 —— 该用例在 Task 3 的 SessionController
 * 落地前会因路由 404 而非 401 失败,故先 @Disabled,Task 3 完成后移除注解并重新验证。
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
    @Disabled("等待 Task 3 的 SessionController")
    void protectedEndpointWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111"))
                .andExpect(status().isUnauthorized());
    }
}
