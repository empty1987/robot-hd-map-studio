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
}
