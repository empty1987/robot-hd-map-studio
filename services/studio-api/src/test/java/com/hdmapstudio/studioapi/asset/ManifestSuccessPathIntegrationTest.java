package com.hdmapstudio.studioapi.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.MinioTestContainerConfig;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ManifestController 成功路径集成测试(M0-6 补测)。
 *
 * <p>{@code ManifestApiIntegrationTest} 只覆盖 409/403/500 三条错误路径(均不需要
 * 真实 MinIO 对象存在)。本测试用真实 MinIO Testcontainer 补上此前只靠手动调用
 * 真实系统验证过、从未固化成自动化回归的成功路径:上传真实的 manifest.json + 3 个
 * potree 对象 → 触发 manifest 写回 → 读取 manifest 端点 → 断言签出的 3 个预签名 URL
 * 不只是字符串形状正确,而是真的能发起 HTTP 请求拉到对应字节内容(而不是仅仅
 * 断言 URL 包含预期的路径子串)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(
        initializers = {PostgresTestContainerConfig.class, MinioTestContainerConfig.class})
class ManifestSuccessPathIntegrationTest {

    private static final String BUCKET = "hdmap-point-cloud-test";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @BeforeAll
    static void ensureBucketExists() throws Exception {
        MinioClient client = testMinioClient();
        if (!client.bucketExists(BucketExistsArgs.builder().bucket(BUCKET).build())) {
            client.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
        }
    }

    private static MinioClient testMinioClient() {
        return MinioClient.builder()
                .endpoint(MinioTestContainerConfig.MINIO.getS3URL())
                .credentials(
                        MinioTestContainerConfig.MINIO.getUserName(),
                        MinioTestContainerConfig.MINIO.getPassword())
                .region("us-east-1")
                .build();
    }

    @Test
    void manifestEndpointSignsThreeFetchablePresignedUrls() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String gatewayToken = JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
        String registerResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/success-path.pcd",
                                 "srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "9".repeat(64))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(registerResponse).get("id").asText();

        MinioClient client = testMinioClient();
        String prefix = "manifests/" + assetId + "/potree/";
        byte[] metadataBytes = "{\"version\":\"2.0\"}".getBytes(StandardCharsets.UTF_8);
        byte[] octreeBytes = "fake-octree-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] hierarchyBytes = "fake-hierarchy-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] rawPointsBytes = "fake-raw-points-bytes".getBytes(StandardCharsets.UTF_8);
        putObject(client, prefix + "metadata.json", metadataBytes);
        putObject(client, prefix + "octree.bin", octreeBytes);
        putObject(client, prefix + "hierarchy.bin", hierarchyBytes);
        String rawPointsKey = "raw/success-path.pcd";
        putObject(client, rawPointsKey, rawPointsBytes);

        // 与 asset-worker processAsset.ts 写出的真实 manifest.json 同构:potree 里三个
        // Uri 字段、以及 rawPointsUri,都是内部 s3:// 路径(等待 ManifestController
        // 重签为预签名 URL),不是预签名 URL 本身。rawPointsUri 是点数不超过
        // FULL_LOAD_MAX_POINTS 时才会有的字段(见 processAsset.ts),这里模拟"点数很少,
        // 前端整体加载"的场景。
        String manifestJson = """
                {"pointCloudAssetId":"%s","srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                 "boundingBox":[0,0,0,10,10,10],
                 "pointCount":2,
                 "rawPointsUri":"s3://%s/%s",
                 "potree":{"metadataUri":"s3://%s/%smetadata.json",
                           "octreeUri":"s3://%s/%soctree.bin",
                           "hierarchyUri":"s3://%s/%shierarchy.bin"},
                 "trajectory":[]}
                """.formatted(
                assetId, BUCKET, rawPointsKey, BUCKET, prefix, BUCKET, prefix, BUCKET, prefix);
        String manifestKey = "manifests/" + assetId + "/manifest.json";
        putObject(client, manifestKey, manifestJson.getBytes(StandardCharsets.UTF_8));

        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://%s/%s\"}".formatted(BUCKET, manifestKey)))
                .andExpect(status().isOk());

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String manifestResponse = mockMvc.perform(get(
                        "/api/v1/map-sessions/{sessionId}/point-cloud/manifest", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.potree.metadataUri").exists())
                .andExpect(jsonPath("$.potree.octreeUri").exists())
                .andExpect(jsonPath("$.potree.hierarchyUri").exists())
                .andExpect(jsonPath("$.rawPointsUri").exists())
                .andReturn().getResponse().getContentAsString();

        var responseNode = objectMapper.readTree(manifestResponse);
        var potree = responseNode.get("potree");
        // 真正拉取每个签出的 URL,逐字节比对——不是断言字符串形状,是证明签名真的可用。
        assertThat(fetchBytes(potree.get("metadataUri").asText())).isEqualTo(metadataBytes);
        assertThat(fetchBytes(potree.get("octreeUri").asText())).isEqualTo(octreeBytes);
        assertThat(fetchBytes(potree.get("hierarchyUri").asText())).isEqualTo(hierarchyBytes);
        assertThat(fetchBytes(responseNode.get("rawPointsUri").asText())).isEqualTo(rawPointsBytes);
    }

    @Test
    void manifestEndpointLeavesRawPointsUriNullWhenAbsent() throws Exception {
        String sessionId = SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper);
        String gatewayToken = JwtTestSupport.tokenFor(jwtService, "gateway-2", "ROBOT_GATEWAY");
        String registerResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/huge.pcd",
                                 "srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "8".repeat(64))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(registerResponse).get("id").asText();

        MinioClient client = testMinioClient();
        String prefix = "manifests/" + assetId + "/potree/";
        putObject(client, prefix + "metadata.json", "{}".getBytes(StandardCharsets.UTF_8));
        putObject(client, prefix + "octree.bin", "octree".getBytes(StandardCharsets.UTF_8));
        putObject(client, prefix + "hierarchy.bin", "hierarchy".getBytes(StandardCharsets.UTF_8));

        // 千万级点云场景:processAsset.ts 不会写 rawPointsUri,manifest.json 里就没有
        // 这个字段(等价于反序列化后是 null)——ManifestController 不应该尝试给一个
        // 不存在的对象签名(那会直接 500)。
        String manifestJson = """
                {"pointCloudAssetId":"%s","srid":4547,"origin":{"srid":4547,"x":0,"y":0,"z":0},
                 "boundingBox":[0,0,0,10,10,10],
                 "pointCount":10653336,
                 "potree":{"metadataUri":"s3://%s/%smetadata.json",
                           "octreeUri":"s3://%s/%soctree.bin",
                           "hierarchyUri":"s3://%s/%shierarchy.bin"},
                 "trajectory":[]}
                """.formatted(assetId, BUCKET, prefix, BUCKET, prefix, BUCKET, prefix);
        String manifestKey = "manifests/" + assetId + "/manifest.json";
        putObject(client, manifestKey, manifestJson.getBytes(StandardCharsets.UTF_8));

        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-2", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://%s/%s\"}".formatted(BUCKET, manifestKey)))
                .andExpect(status().isOk());

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-2", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}/point-cloud/manifest", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawPointsUri").doesNotExist());
    }

    private static void putObject(MinioClient client, String key, byte[] content) throws Exception {
        client.putObject(PutObjectArgs.builder()
                .bucket(BUCKET)
                .object(key)
                .stream(new ByteArrayInputStream(content), content.length, -1)
                .build());
    }

    private static byte[] fetchBytes(String presignedUrl) throws Exception {
        HttpClient httpClient = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(presignedUrl)).GET().build();
        HttpResponse<byte[]> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }
}
