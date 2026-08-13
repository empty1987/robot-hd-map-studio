package com.hdmapstudio.studioapi.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
 * AssetModule 端到端集成测试(M0 Task 4)。
 *
 * <p>覆盖四种场景:
 * <ol>
 *   <li>SESSION_NOT_FOUND:sessionId 不存在 → 404 + SESSION_NOT_FOUND;</li>
 *   <li>ASSET_COORDINATE_ORIGIN_MISSING:origin 给全但 srid=0 → 400 + ASSET_COORDINATE_ORIGIN_MISSING;</li>
 *   <li>origin 字段整体缺失 → 被 Bean Validation 拦在服务之前,400 + VALIDATION_ERROR;</li>
 *   <li>幂等登记:同 sha256 + 同坐标 → 返回同一 asset id,且会话 pointCloudAssetId 被绑定;</li>
 *   <li>ASSET_HASH_MISMATCH:同 sha256 + 不同坐标 → 400 + ASSET_HASH_MISMATCH。</li>
 * </ol>
 *
 * <p>使用 PostgresTestContainerConfig 启动 postgis:16-3.4 容器,Flyway 自动建表。
 * 每个用例先通过 SessionModule 端点创建项目+会话作为前置夹具。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class AssetApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    /** 创建项目+会话作为资产登记的前置夹具,返回 sessionId。 */
    private String createSessionFixture() throws Exception {
        return SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
    }

    /** ROBOT_GATEWAY 角色令牌(资产登记由网关侧发起)。 */
    private String gatewayToken() {
        return JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
    }

    @Test
    void registerAssetForUnknownSessionReturns404() throws Exception {
        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"99999999-9999-9999-9999-999999999999",
                                 "sha256":"%s","rawUri":"s3://raw/1.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted("a".repeat(64))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void registerAssetWithZeroSridReturnsCoordinateOriginMissing() throws Exception {
        // srid=0 表示"坐标基准没填",是 AssetService 的领域校验(不是字段缺失),
        // 所以 origin 对象要给全——否则会先被 Bean Validation 的 @NotNull 拦下,
        // 测不到这条领域分支。两条路径分别由本用例和下一个用例覆盖。
        String sessionId = createSessionFixture();
        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s",
                                 "rawUri":"s3://raw/1.pcd","srid":0,
                                 "origin":{"srid":0,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "b".repeat(64))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSET_COORDINATE_ORIGIN_MISSING"));
    }

    @Test
    void registerAssetWithOriginFieldAbsentIsRejectedByBeanValidation() throws Exception {
        // 契约里 origin 是必填字段。加上 Bean Validation provider 之后,整个字段缺失
        // 会在进入 AssetService 之前就被挡住,返回 400 + VALIDATION_ERROR。
        // (在补上 provider 之前,@Valid 是空转的,这条路径根本不存在。)
        String sessionId = createSessionFixture();
        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s",
                                 "rawUri":"s3://raw/1.pcd","srid":4547,
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "b".repeat(64))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void registeringSameAssetTwiceIsIdempotentAndBindsSession() throws Exception {
        String sessionId = createSessionFixture();
        String sha256 = "c".repeat(64);
        String payload = """
                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/2.pcd","srid":4547,
                 "origin":{"srid":4547,"x":1,"y":2,"z":3},
                 "capturedAt":"2026-08-06T00:00:00Z"}
                """.formatted(sessionId, sha256);

        String firstResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String firstId = objectMapper.readTree(firstResponse).get("id").asText();

        String secondResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andReturn().getResponse().getContentAsString();
        String secondId = objectMapper.readTree(secondResponse).get("id").asText();

        assertThat(secondId).isEqualTo(firstId);

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.pointCloudAssetId").value(firstId));
    }

    @Test
    void registeringSameHashWithDifferentOriginReturnsMismatch() throws Exception {
        String sessionId = createSessionFixture();
        String sha256 = "d".repeat(64);

        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/3.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, sha256)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/3.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":99,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, sha256)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSET_HASH_MISMATCH"));
    }

    @Test
    void registeringHighPrecisionOriginTwiceIsIdempotent() throws Exception {
        String sessionId = createSessionFixture();
        String sha256 = "e".repeat(64);
        // 坐标超过 double 的 15-16 位有效数字,验证截断后幂等比较不误报冲突
        // (回归防护:旧实现用 BigDecimal.valueOf(storedDouble).compareTo(originalBigDecimal),
        //  对高精度输入返回非零,会把幂等重注册误报为 ASSET_HASH_MISMATCH)
        String payload = """
                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/4.pcd","srid":4547,
                 "origin":{"srid":4547,"x":1.12345678901234567890,"y":2.98765432109876543210,"z":3.11111111111111111111},
                 "capturedAt":"2026-08-06T00:00:00Z"}
                """.formatted(sessionId, sha256);

        String firstResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String firstId = objectMapper.readTree(firstResponse).get("id").asText();

        String secondResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String secondId = objectMapper.readTree(secondResponse).get("id").asText();

        assertThat(secondId).isEqualTo(firstId);
    }
}
