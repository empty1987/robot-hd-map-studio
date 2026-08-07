package com.hdmapstudio.studioapi.session;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SessionModule 端到端集成测试(M0 Task 3)。
 *
 * <p>覆盖三条主线:
 * <ol>
 *   <li>角色鉴权:MAP_EDITOR 创建项目 → 403 + ApiError(FORBIDDEN) + traceId 非空;</li>
 *   <li>正向链路:SYSTEM_WORKER 创建项目 → 创建会话 → MAP_EDITOR 读取会话,状态 ASSET_INGESTED;</li>
 *   <li>异常路径:读取不存在的会话 → 404 + ApiError(SESSION_NOT_FOUND)。</li>
 * </ol>
 *
 * <p>使用 PostgresTestContainerConfig 启动 postgis:16-3.4 容器,Flyway 自动建表,
 * 测试之间共享同一数据库容器但每个用例独立写入数据(项目 ID 随机,不冲突)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SessionApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createProjectRequiresSystemWorkerRole() throws Exception {
        // MAP_EDITOR 角色无权创建项目,期望 403 + FORBIDDEN + traceId 非空
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String projectPayload =
                """
                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,\
"origin":{"srid":4547,"x":0,"y":0,"z":0}}
                """;

        mockMvc.perform(
                        post("/api/v1/map-projects")
                                .header("Authorization", "Bearer " + editorToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(projectPayload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void createProjectAndSessionThenReadItBack() throws Exception {
        // 正向链路:SYSTEM_WORKER 建项目 → 建会话 → MAP_EDITOR 读回
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        String projectPayload =
                """
                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,\
"origin":{"srid":4547,"x":0,"y":0,"z":0}}
                """;

        // 1. 创建项目
        String projectResponse =
                mockMvc.perform(
                                post("/api/v1/map-projects")
                                        .header("Authorization", "Bearer " + workerToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(projectPayload))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        String projectId = objectMapper.readTree(projectResponse).get("id").asText();

        // 2. 在项目下创建会话,初始状态应为 ASSET_INGESTED
        String sessionResponse =
                mockMvc.perform(
                                post("/api/v1/map-projects/{projectId}/sessions", projectId)
                                        .header("Authorization", "Bearer " + workerToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"createdBy\":\"tester\"}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.status").value("ASSET_INGESTED"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        String sessionId = objectMapper.readTree(sessionResponse).get("id").asText();

        // 3. 用 MAP_EDITOR 令牌读取会话,校验 projectId 与状态
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(
                        get("/api/v1/map-sessions/{sessionId}", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId))
                .andExpect(jsonPath("$.status").value("ASSET_INGESTED"));
    }

    @Test
    void getUnknownSessionReturns404WithSessionNotFoundCode() throws Exception {
        // 读取不存在的会话,期望 404 + SESSION_NOT_FOUND
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(
                        get("/api/v1/map-sessions/{sessionId}",
                                "99999999-9999-9999-9999-999999999999")
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }
}
