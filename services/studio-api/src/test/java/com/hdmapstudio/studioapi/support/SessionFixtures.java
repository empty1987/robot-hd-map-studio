package com.hdmapstudio.studioapi.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 测试专用会话夹具:创建项目 + 会话,返回 sessionId。
 *
 * <p>从 {@code AssetApiIntegrationTest} 与 {@code SessionApiIntegrationTest} 中抽取的
 * 重复逻辑,供任何需要"已存在会话"前置状态的集成测试复用(DRY)。
 */
public class SessionFixtures {

    public static String createSessionFixture(
            MockMvc mockMvc, JwtService jwtService, ObjectMapper objectMapper) throws Exception {
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        String projectResponse = mockMvc.perform(post("/api/v1/map-projects")
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0}}
                                """))
                .andReturn().getResponse().getContentAsString();
        String projectId = objectMapper.readTree(projectResponse).get("id").asText();

        String sessionResponse = mockMvc.perform(post(
                        "/api/v1/map-projects/{projectId}/sessions", projectId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(sessionResponse).get("id").asText();
    }

    /**
     * 创建项目 + 会话,并登记一份点云资产绑定到该会话,返回 sessionId。
     *
     * <p>RevisionModule 拒绝为"尚未绑定点云资产"的会话开草稿(CLAUDE.md 冻结的
     * 哈希链不变量),所以所有编辑相关的集成测试都要用这个夹具而不是
     * {@link #createSessionFixture}。每次调用生成互不相同的 sha256,避免撞上
     * AssetModule "同 sha256 + 不同坐标 → ASSET_HASH_MISMATCH" 的幂等判定。
     */
    public static String createSessionWithAssetFixture(
            MockMvc mockMvc, JwtService jwtService, ObjectMapper objectMapper) throws Exception {
        String sessionId = createSessionFixture(mockMvc, jwtService, objectMapper);
        String gatewayToken = JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
        String sha256 = randomSha256Hex();

        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/fixture.pcd",
                                 "srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-12T00:00:00Z"}
                                """.formatted(sessionId, sha256)))
                .andReturn();
        return sessionId;
    }

    /** 生成 64 位十六进制字符串充当 sha256(内容不需要真实,只需唯一)。 */
    private static String randomSha256Hex() {
        return (java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID())
                .replace("-", "")
                .substring(0, 64);
    }
}
