package com.hdmapstudio.studioapi.asset;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ManifestModule 端到端集成测试(M0-3 Task 2)。
 *
 * <p>覆盖两种场景:
 * <ol>
 *   <li>会话尚未绑定点云资产时读取 manifest → 409 + MANIFEST_NOT_READY;</li>
 *   <li>非 SYSTEM_WORKER 角色调用 manifest 写回端点 → 403。</li>
 * </ol>
 *
 * <p>两个用例都不需要真实 MinIO:manifestUri 始终为 null,请求在读到
 * MinIO 之前就已经被业务校验/鉴权拦截。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ManifestApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void manifestNotReadyReturns409BeforeAssetRegistered() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}/point-cloud/manifest", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MANIFEST_NOT_READY"));
    }

    @Test
    void updateManifestRequiresSystemWorkerRole() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest",
                        "11111111-1111-1111-1111-111111111111")
                        .header("Authorization", "Bearer " + editorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://bucket/manifests/x/manifest.json\"}"))
                .andExpect(status().isForbidden());
    }
}
