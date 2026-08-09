package com.hdmapstudio.studioapi.asset;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
 * ManifestModule 端到端集成测试(M0-3 Task 2 + 终审修复)。
 *
 * <p>覆盖场景:
 * <ol>
 *   <li>会话尚未绑定点云资产时读取 manifest → 409 + MANIFEST_NOT_READY;</li>
 *   <li>非 SYSTEM_WORKER 角色调用 manifest 写回端点 → 403;</li>
 *   <li>manifestUri 被写成畸形 URI(objectKeyFromUri 解析抛出)时读取 manifest →
 *       500 + INTERNAL_ERROR,且响应体不泄露异常内部细节(Fix 3 + Fix 4)。</li>
 * </ol>
 *
 * <p>前两个用例不需要真实 MinIO:manifestUri 始终为 null,请求在读到
 * MinIO 之前就已经被业务校验/鉴权拦截。第三个用例覆盖的是
 * objectKeyFromUri 在 try 块内抛出 IllegalArgumentException 的路径——
 * 该路径在到达 MinIO 客户端之前就已经失败,所以同样不需要真实 MinIO。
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

    @Test
    void malformedManifestUriReturns500WithGenericMessageNoInternalsLeaked() throws Exception {
        // 前置:创建会话 + 登记资产(自动绑定到会话)。
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String gatewayToken = JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
        String registerResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/manifest-fix.pcd",
                                 "srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "f".repeat(64))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(registerResponse).get("id").asText();

        // 写回一个畸形 manifestUri(未编码的空格,URI.create 会抛
        // IllegalArgumentException),模拟 objectKeyFromUri 解析失败的场景。
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"not a valid uri with spaces\"}"))
                .andExpect(status().isOk());

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}/point-cloud/manifest", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                // 响应体不得包含畸形 URI 原文或异常类名等内部细节,只允许通用消息
                .andExpect(jsonPath("$.message").value("读取 manifest 失败"));
    }
}
