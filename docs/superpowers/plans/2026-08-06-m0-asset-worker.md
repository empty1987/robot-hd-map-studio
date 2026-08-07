# M0-3: asset-worker Manifest Stub Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 `asset-worker`:接收原始点云 fixture(PCD ASCII + 轨迹 JSON),校验 sha256,做网格分块生成 `ChunkManifest`,把分块二进制与 manifest.json 写入 MinIO,再回调 `studio-api` 写回 `manifestUri`。同时补齐 `studio-api` 侧缺失的 manifest 读取(含短时预签名 URL)与 manifest 写回端点。

**Architecture:** `asset-worker` 是独立的 Node/TS Fastify 服务,不与 `studio-api` 同进程,通过 HTTP 被显式触发(M0 阶段由夹具脚本触发,替代真实任务队列,是明确标注的适配器,未来替换为消息队列消费者)。分块算法是纯函数,不依赖网络 I/O,可独立单元测试。

**Tech Stack:** Node 20、TypeScript strict、Fastify、`@aws-sdk/client-s3`(MinIO 兼容 S3 协议)、Vitest、`testcontainers`(Node 版,用于 MinIO 集成测试)。`studio-api` 侧新增 `io.minio:minio` Java SDK 用于生成预签名 URL。

## Global Constraints

- 点云原始文件只读:asset-worker 只从 MinIO 读取原始 fixture,绝不写回或覆盖 raw 对象。
- 分块与 manifest 生成失败不得静默——任何阶段失败必须返回非 2xx 并保留 `point_cloud_asset.manifest_uri` 为 `null`,不写入部分产物的 URI。
- 本计划采用[[2026-08-06-m0-workspace-contracts-compose]]确定的自定义轻量网格分块方案(非 PotreeConverter/octree),M0 只产出单一 LOD(`lod: 0`),真实多级 LOD 留待后续性能里程碑。
- `studio-api` 生成的分块访问 URL 必须是短时预签名(建议 TTL 15 分钟),不得返回永久公开 URL。
- 服务间调用(asset-worker → studio-api)使用 `SYSTEM_WORKER` 角色令牌;M0 阶段允许通过 `/api/v1/dev/tokens` 自签发,必须在代码中标注 TODO(替换为服务间 mTLS/OAuth2 client-credentials)。

---

## 文件结构总览

```text
services/studio-api/src/main/java/com/hdmapstudio/studioapi/
├── asset/
│   ├── AssetController.java          # 修改:新增 PATCH manifest 端点
│   ├── AssetService.java             # 修改:新增 updateManifestUri
│   └── ManifestController.java       # 新增:GET manifest(含预签名)
└── storage/
    └── MinioConfig.java              # 新增

services/asset-worker/
├── package.json
├── tsconfig.json
├── vitest.config.ts
├── src/
│   ├── server.ts
│   ├── chunking.ts
│   ├── pcdParser.ts
│   ├── storageClient.ts
│   ├── studioApiClient.ts
│   └── processAsset.ts
└── test/
    ├── chunking.test.ts
    ├── pcdParser.test.ts
    ├── fixtures/
    │   ├── tiny-cube.pcd
    │   └── tiny-trajectory.json
    └── processAsset.integration.test.ts
```

---

### Task 1: 扩展 OpenAPI 契约 —— manifest 写回与读取

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`

**Interfaces:**
- Consumes: [[2026-08-06-m0-workspace-contracts-compose]] 已定义的 `ChunkManifest`/`PointCloudAsset`/`ErrorCode`
- Produces: `UpdateAssetManifestRequest` schema、`PATCH /api/v1/gateway/assets/{assetId}/manifest` 路径、新增错误码 `MANIFEST_NOT_READY`——是 Task 2-5 的契约基础。

- [ ] **Step 1: 在 `ErrorCode` 枚举中新增 `MANIFEST_NOT_READY`**

```yaml
    ErrorCode:
      type: string
      enum:
        - UNAUTHORIZED
        - FORBIDDEN
        - PROJECT_NOT_FOUND
        - SESSION_NOT_FOUND
        - ASSET_NOT_FOUND
        - ASSET_HASH_MISMATCH
        - ASSET_COORDINATE_ORIGIN_MISSING
        - ASSET_INCOMPLETE
        - MANIFEST_NOT_READY
        - VALIDATION_ERROR
        - INTERNAL_ERROR
```

- [ ] **Step 2: 新增 `UpdateAssetManifestRequest` schema(追加到 `components.schemas`)**

```yaml
    UpdateAssetManifestRequest:
      type: object
      required: [manifestUri]
      properties:
        manifestUri:
          type: string
```

- [ ] **Step 3: 新增路径 `/gateway/assets/{assetId}/manifest`(追加到 `paths`)**

```yaml
  /gateway/assets/{assetId}/manifest:
    patch:
      operationId: updateAssetManifest
      summary: asset-worker 回写分块 manifest 存储位置
      security:
        - bearerAuth: [SYSTEM_WORKER]
      parameters:
        - name: assetId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/UpdateAssetManifestRequest"
      responses:
        "200":
          description: 已更新
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/PointCloudAsset"
        "404":
          $ref: "#/components/responses/NotFound"
```

- [ ] **Step 4: 给 `GET /map-sessions/{sessionId}/point-cloud/manifest` 补充 404 响应说明(该端点已存在,仅补充响应文档)**

在已有的 `get: responses:` 下追加(与 `401`/`403`/`404` 同级):

```yaml
        "409":
          description: manifest 尚未生成(asset-worker 处理中)
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ApiError"
```

- [ ] **Step 5: 验证 contracts 仍能生成且类型检查通过**

Run: `pnpm --filter @hdmap/contracts run typecheck`
Expected: PASS。

- [ ] **Step 6: Commit**

```bash
git add packages/contracts/openapi/studio-api.yaml
git commit -m "feat(contracts): 新增 manifest 写回端点与 MANIFEST_NOT_READY 错误码"
```

---

### Task 2: studio-api 补齐 manifest 写回与预签名读取端点

**Files:**
- Modify: `services/studio-api/pom.xml`(新增 `io.minio:minio` 依赖)
- Modify: `services/studio-api/src/main/resources/application.yml`(新增 MinIO 配置)
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/storage/MinioConfig.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/AssetService.java`(新增 `updateManifestUri`)
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/AssetController.java`(新增 PATCH 端点)
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/ManifestController.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/ManifestApiIntegrationTest.java`

**Interfaces:**
- Consumes: [[2026-08-06-m0-db-studio-api]] 的 `AssetService`/`SessionService`/`ApiException`
- Produces: `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 返回带**短时预签名 chunk URL** 的 `ChunkManifest` —— 是 M0-4(前端 `point-cloud-runtime`)拉取分块数据的唯一入口。

- [ ] **Step 1: `pom.xml` 新增依赖**

```xml
    <dependency>
      <groupId>io.minio</groupId>
      <artifactId>minio</artifactId>
      <version>8.5.12</version>
    </dependency>
```

- [ ] **Step 2: `application.yml` 新增 MinIO 配置(注意区分内部与公网端点)**

```yaml
minio:
  # 内部端点:studio-api 进程用它读取 manifest.json(容器间 DNS,如 docker-compose 内的 `minio`)。
  endpoint: ${MINIO_ENDPOINT:http://localhost:9000}
  # 公网端点:只用于生成预签名 URL 字符串,浏览器必须能直接访问它。
  # 预签名是纯本地 HMAC 签名运算,不需要网络连通到这个地址,所以两个端点可以不同。
  public-endpoint: ${MINIO_PUBLIC_ENDPOINT:http://localhost:9000}
  access-key: ${MINIO_ROOT_USER:hdmap_minio}
  secret-key: ${MINIO_ROOT_PASSWORD:hdmap_minio_dev_password}
  bucket: ${MINIO_BUCKET:hdmap-point-cloud}
  presigned-url-ttl-minutes: 15
```

- [ ] **Step 3: 写 `storage/MinioConfig.java`(内部读取客户端 + 仅用于签名的公网客户端)**

```java
package com.hdmapstudio.studioapi.storage;

import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MinioConfig {

    public static final String INTERNAL = "minioInternalClient";
    public static final String PRESIGN = "minioPresignClient";

    // 供 studio-api 进程自己读写对象(如读取 manifest.json),必须使用容器间可达的地址。
    @Bean(INTERNAL)
    public MinioClient minioInternalClient(
            @Value("${minio.endpoint}") String endpoint,
            @Value("${minio.access-key}") String accessKey,
            @Value("${minio.secret-key}") String secretKey) {
        return MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
    }

    // 只用于生成预签名 URL 字符串——签名是本地 HMAC 运算,不需要真的连接到这个端点,
    // 所以可以放心配置成浏览器可达的地址(如宿主机映射端口),即使 studio-api 容器内
    // 无法直接网络访问它也没关系。
    @Bean(PRESIGN)
    public MinioClient minioPresignClient(
            @Value("${minio.public-endpoint}") String publicEndpoint,
            @Value("${minio.access-key}") String accessKey,
            @Value("${minio.secret-key}") String secretKey) {
        return MinioClient.builder()
                .endpoint(publicEndpoint)
                .credentials(accessKey, secretKey)
                .build();
    }
}
```

`@Qualifier` 用法见 Step 6 的 `ManifestController`。

- [ ] **Step 4: `AssetService` 新增 `updateManifestUri` 与内部读取方法**

在 `AssetService.java` 中追加:

```java
    public PointCloudAsset updateManifestUri(UUID assetId, String manifestUri) {
        PointCloudAssetEntity entity = assetRepository.findById(assetId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.ASSET_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "点云资产不存在: " + assetId));
        entity.setManifestUri(manifestUri);
        return toApiModel(assetRepository.save(entity));
    }

    PointCloudAssetEntity findByIdOrThrow(UUID assetId) {
        return assetRepository.findById(assetId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.ASSET_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "点云资产不存在: " + assetId));
    }
```

- [ ] **Step 5: `AssetController` 新增 PATCH 端点**

在 `AssetController.java` 中追加:

```java
    @PatchMapping("/assets/{assetId}/manifest")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public com.hdmapstudio.studioapi.contracts.PointCloudAsset updateManifest(
            @PathVariable java.util.UUID assetId,
            @jakarta.validation.Valid @RequestBody
                    com.hdmapstudio.studioapi.contracts.UpdateAssetManifestRequest request) {
        return assetService.updateManifestUri(assetId, request.getManifestUri());
    }
```

(记得在文件顶部补充 `import org.springframework.web.bind.annotation.PatchMapping;` 与 `import org.springframework.web.bind.annotation.PathVariable;` 若尚未导入。)

- [ ] **Step 6: 写 `ManifestController.java`(读取 manifest.json 并重写为短时预签名 URL)**

```java
package com.hdmapstudio.studioapi.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ChunkManifest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.session.MapSessionRepository;
import com.hdmapstudio.studioapi.storage.MinioConfig;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.http.Method;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/map-sessions")
public class ManifestController {

    private final MapSessionRepository sessionRepository;
    private final PointCloudAssetRepository assetRepository;
    private final MinioClient internalMinioClient;
    private final MinioClient presignMinioClient;
    private final ObjectMapper objectMapper;
    private final String bucket;
    private final int presignedTtlMinutes;

    public ManifestController(
            MapSessionRepository sessionRepository,
            PointCloudAssetRepository assetRepository,
            @Qualifier(MinioConfig.INTERNAL) MinioClient internalMinioClient,
            @Qualifier(MinioConfig.PRESIGN) MinioClient presignMinioClient,
            ObjectMapper objectMapper,
            @Value("${minio.bucket}") String bucket,
            @Value("${minio.presigned-url-ttl-minutes}") int presignedTtlMinutes) {
        this.sessionRepository = sessionRepository;
        this.assetRepository = assetRepository;
        this.internalMinioClient = internalMinioClient;
        this.presignMinioClient = presignMinioClient;
        this.objectMapper = objectMapper;
        this.bucket = bucket;
        this.presignedTtlMinutes = presignedTtlMinutes;
    }

    @GetMapping("/{sessionId}/point-cloud/manifest")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ChunkManifest getManifest(@PathVariable UUID sessionId) throws Exception {
        var session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SESSION_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "会话不存在: " + sessionId));
        if (session.getPointCloudAssetId() == null) {
            throw new ApiException(
                    ErrorCode.MANIFEST_NOT_READY, HttpStatus.CONFLICT, "会话尚未绑定点云资产");
        }
        var asset = assetRepository.findById(session.getPointCloudAssetId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.ASSET_NOT_FOUND, HttpStatus.NOT_FOUND, "点云资产不存在"));
        if (asset.getManifestUri() == null) {
            throw new ApiException(
                    ErrorCode.MANIFEST_NOT_READY, HttpStatus.CONFLICT, "manifest 尚未生成");
        }

        String manifestKey = objectKeyFromUri(asset.getManifestUri());
        byte[] manifestBytes;
        try (var stream = internalMinioClient.getObject(
                GetObjectArgs.builder().bucket(bucket).object(manifestKey).build())) {
            manifestBytes = stream.readAllBytes();
        }
        ChunkManifest manifest = objectMapper.readValue(manifestBytes, ChunkManifest.class);

        for (var chunk : manifest.getChunks()) {
            String chunkKey = objectKeyFromUri(chunk.getUri());
            String presigned = presignMinioClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(bucket)
                            .object(chunkKey)
                            .expiry(presignedTtlMinutes, java.util.concurrent.TimeUnit.MINUTES)
                            .build());
            chunk.setUri(presigned);
        }
        return manifest;
    }

    private String objectKeyFromUri(String uri) {
        // 约定:asset-worker 写入的 URI 形如 s3://{bucket}/{key},这里只取 key 部分。
        URI parsed = URI.create(uri);
        String path = parsed.getPath();
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
```

- [ ] **Step 7: 写失败测试(RED)验证写回与预签名读取链路**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/ManifestApiIntegrationTest.java`,复用 `AssetApiIntegrationTest` 中的 `createSessionFixture()` 模式(建议抽取为 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/SessionFixtures.java` 静态方法,避免重复):

```java
package com.hdmapstudio.studioapi.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
```

然后把 `AssetApiIntegrationTest` 与 `SessionApiIntegrationTest` 中重复的私有 `createSessionFixture` 方法体替换为调用 `SessionFixtures.createSessionFixture(mockMvc, jwtService, objectMapper)`(消除重复,符合 DRY)。

```java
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
```

Run(实现 Step 1-6 之前): `mvn -q -f services/studio-api/pom.xml test -Dtest=ManifestApiIntegrationTest`
Expected: FAIL(端点不存在,404 而非预期的 409/403)。

- [ ] **Step 8: 运行验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=ManifestApiIntegrationTest`
Expected: PASS。

- [ ] **Step 9: 跑全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: `BUILD SUCCESS`。

- [ ] **Step 10: Commit**

```bash
git add services/studio-api/pom.xml services/studio-api/src/main/resources/application.yml services/studio-api/src/main/java/com/hdmapstudio/studioapi/storage services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/SessionFixtures.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset
git commit -m "feat(studio-api): manifest 写回与短时预签名读取端点"
```

---

### Task 3: asset-worker 项目骨架

**Files:**
- Create: `services/asset-worker/package.json`
- Create: `services/asset-worker/tsconfig.json`
- Create: `services/asset-worker/vitest.config.ts`
- Create: `services/asset-worker/src/server.ts`

**Interfaces:**
- Consumes: `@hdmap/contracts`(pnpm workspace 内部依赖)
- Produces: 可通过 `pnpm --filter @hdmap/asset-worker dev` 启动、`GET /health` 返回 200 的 Fastify 应用骨架,供 Task 4-6 添加业务路由。

- [ ] **Step 1: 创建 `package.json`**

```json
{
  "name": "@hdmap/asset-worker",
  "version": "0.0.0",
  "private": true,
  "type": "module",
  "scripts": {
    "dev": "tsx watch src/server.ts",
    "build": "tsc -p tsconfig.json",
    "start": "node dist/server.js",
    "test": "vitest run",
    "typecheck": "tsc --noEmit"
  },
  "dependencies": {
    "@hdmap/contracts": "workspace:*",
    "@aws-sdk/client-s3": "^3.637.0",
    "@aws-sdk/s3-request-presigner": "^3.637.0",
    "fastify": "^4.28.1"
  },
  "devDependencies": {
    "typescript": "^5.5.4",
    "tsx": "^4.19.0",
    "vitest": "^2.0.5",
    "testcontainers": "^10.13.1",
    "@types/node": "^20.16.5"
  }
}
```

- [ ] **Step 2: 创建 `tsconfig.json`**

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "outDir": "dist",
    "rootDir": "src",
    "declaration": false
  },
  "include": ["src"]
}
```

- [ ] **Step 3: 创建 `vitest.config.ts`**

```typescript
import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/**/*.test.ts"],
    testTimeout: 60_000,
  },
});
```

- [ ] **Step 4: 创建 `src/server.ts`(最小骨架)**

```typescript
import Fastify from "fastify";

export function buildServer() {
  const app = Fastify({ logger: true });

  app.get("/health", async () => ({ status: "UP" }));

  return app;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const app = buildServer();
  app.listen({ port: Number(process.env.PORT ?? 4000), host: "0.0.0.0" });
}
```

- [ ] **Step 5: 安装依赖并验证健康检查**

Run: `pnpm install && pnpm --filter @hdmap/asset-worker run build && node services/asset-worker/dist/server.js &`
等待启动后: `curl -sf http://localhost:4000/health`
Expected: `{"status":"UP"}`,随后停止进程。

- [ ] **Step 6: Commit**

```bash
git add services/asset-worker/package.json services/asset-worker/tsconfig.json services/asset-worker/vitest.config.ts services/asset-worker/src/server.ts pnpm-lock.yaml
git commit -m "chore(asset-worker): 初始化 Fastify 服务骨架"
```

---

### Task 4: 网格分块纯函数(TDD)

**Files:**
- Create: `services/asset-worker/src/chunking.ts`
- Create: `services/asset-worker/test/chunking.test.ts`

**Interfaces:**
- Consumes: 无(纯函数,输入为内存中的点数组)
- Produces: `chunkPoints(points: Float32Array, cellSizeMeters: number): PointChunk[]`,供 Task 6 的 `processAsset.ts` 消费;`PointChunk` 类型是 Task 5(存储上传)和 Task 6(manifest 组装)共同依赖的接口。

- [ ] **Step 1: 写失败测试(RED)**

```typescript
import { describe, expect, it } from "vitest";
import { chunkPoints } from "../src/chunking.js";

describe("chunkPoints", () => {
  it("groups points into grid cells by XY position and reports bounding box + count", () => {
    // 6 个点,cellSize=10 时应分成 2 个格子:(0,0) 附近三个点、(15,15) 附近三个点。
    const points = new Float32Array([
      0, 0, 1, 1, 1, 1.2, 2, 2, 0.8, // cell (0,0)
      15, 15, 2, 16, 16, 2.1, 17, 14, 1.9, // cell (1,1)
    ]);

    const chunks = chunkPoints(points, 10);

    expect(chunks).toHaveLength(2);
    const totalPoints = chunks.reduce((sum, c) => sum + c.pointCount, 0);
    expect(totalPoints).toBe(6);

    const firstCell = chunks.find((c) => c.pointCount === 3 && c.boundingBox[0] === 0);
    expect(firstCell).toBeDefined();
    expect(firstCell?.boundingBox).toEqual([0, 0, 0.8, 2, 2, 1.2]);
  });

  it("assigns stable chunkId based on grid coordinates so re-chunking is deterministic", () => {
    const points = new Float32Array([0, 0, 0, 1, 1, 1]);
    const first = chunkPoints(points, 10);
    const second = chunkPoints(points, 10);
    expect(first[0]?.chunkId).toBe(second[0]?.chunkId);
  });

  it("returns empty array for empty input", () => {
    expect(chunkPoints(new Float32Array([]), 10)).toEqual([]);
  });
});
```

Run: `pnpm --filter @hdmap/asset-worker run test -- chunking`
Expected: FAIL(`chunking.ts` 不存在)。

- [ ] **Step 2: 实现 `chunking.ts`(GREEN)**

```typescript
export interface PointChunk {
  chunkId: string;
  lod: number;
  boundingBox: [number, number, number, number, number, number];
  pointCount: number;
  points: Float32Array;
}

/**
 * 按 XY 网格把点云分块。M0 只产出单一 LOD(0);
 * 真实多级 LOD 与屏幕空间误差留待后续性能里程碑。
 */
export function chunkPoints(points: Float32Array, cellSizeMeters: number): PointChunk[] {
  const cells = new Map<string, number[]>();

  for (let i = 0; i < points.length; i += 3) {
    const x = points[i]!;
    const y = points[i + 1]!;
    const cellX = Math.floor(x / cellSizeMeters);
    const cellY = Math.floor(y / cellSizeMeters);
    const key = `${cellX}:${cellY}`;
    if (!cells.has(key)) {
      cells.set(key, []);
    }
    cells.get(key)!.push(i);
  }

  const chunks: PointChunk[] = [];
  for (const [key, indices] of cells) {
    let minX = Infinity, minY = Infinity, minZ = Infinity;
    let maxX = -Infinity, maxY = -Infinity, maxZ = -Infinity;
    const chunkPointsArray = new Float32Array(indices.length * 3);

    indices.forEach((sourceIndex, n) => {
      const x = points[sourceIndex]!;
      const y = points[sourceIndex + 1]!;
      const z = points[sourceIndex + 2]!;
      minX = Math.min(minX, x); maxX = Math.max(maxX, x);
      minY = Math.min(minY, y); maxY = Math.max(maxY, y);
      minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
      chunkPointsArray[n * 3] = x;
      chunkPointsArray[n * 3 + 1] = y;
      chunkPointsArray[n * 3 + 2] = z;
    });

    chunks.push({
      chunkId: `chunk-${key.replace(":", "-")}`,
      lod: 0,
      boundingBox: [minX, minY, minZ, maxX, maxY, maxZ],
      pointCount: indices.length,
      points: chunkPointsArray,
    });
  }

  return chunks;
}
```

- [ ] **Step 3: 运行测试验证通过**

Run: `pnpm --filter @hdmap/asset-worker run test -- chunking`
Expected: PASS(3 个用例)。

- [ ] **Step 4: Commit**

```bash
git add services/asset-worker/src/chunking.ts services/asset-worker/test/chunking.test.ts
git commit -m "feat(asset-worker): 实现网格分块纯函数与单元测试"
```

---

### Task 5: PCD 解析与 MinIO 存储客户端

**Files:**
- Create: `services/asset-worker/src/pcdParser.ts`
- Create: `services/asset-worker/src/storageClient.ts`
- Create: `services/asset-worker/test/pcdParser.test.ts`
- Create: `services/asset-worker/test/fixtures/tiny-cube.pcd`
- Create: `services/asset-worker/test/fixtures/tiny-trajectory.json`

**Interfaces:**
- Consumes: Task 4 的 `PointChunk`
- Produces: `parseAsciiPcd(buffer: Buffer): Float32Array`、`StorageClient.getObject/putObject/objectUri` —— Task 6 的 `processAsset.ts` 依赖两者完成端到端处理。

- [ ] **Step 1: 创建测试 fixture `test/fixtures/tiny-cube.pcd`**

一个最小 ASCII PCD(仅 8 个立方体顶点,足够单元测试解析逻辑;不是端到端演示用的正式夹具,正式去标识化演示夹具由 M0-5 计划创建):

```text
# .PCD v0.7 - Point Cloud Data file format
VERSION 0.7
FIELDS x y z
SIZE 4 4 4
TYPE F F F
COUNT 1 1 1
WIDTH 8
HEIGHT 1
VIEWPOINT 0 0 0 1 0 0 0
POINTS 8
DATA ascii
0.0 0.0 0.0
1.0 0.0 0.0
0.0 1.0 0.0
1.0 1.0 0.0
0.0 0.0 1.0
1.0 0.0 1.0
0.0 1.0 1.0
1.0 1.0 1.0
```

- [ ] **Step 2: 创建测试 fixture `test/fixtures/tiny-trajectory.json`**

```json
[
  { "sequence": 0, "position": [0, 0, 0.5], "headingDeg": 0, "timestamp": "2026-08-06T00:00:00Z" },
  { "sequence": 1, "position": [1, 1, 0.5], "headingDeg": 45, "timestamp": "2026-08-06T00:00:01Z" }
]
```

- [ ] **Step 3: 写失败测试(RED)`test/pcdParser.test.ts`**

```typescript
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { parseAsciiPcd } from "../src/pcdParser.js";

const fixturePath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));

describe("parseAsciiPcd", () => {
  it("parses POINTS count and XYZ values from ASCII PCD", () => {
    const buffer = readFileSync(fixturePath);
    const points = parseAsciiPcd(buffer);

    expect(points.length).toBe(8 * 3);
    expect(Array.from(points.slice(0, 3))).toEqual([0, 0, 0]);
    expect(Array.from(points.slice(-3))).toEqual([1, 1, 1]);
  });

  it("throws a descriptive error when DATA is not ascii", () => {
    const binaryHeader = Buffer.from(
      "VERSION 0.7\nFIELDS x y z\nPOINTS 1\nDATA binary\n",
      "utf-8",
    );
    expect(() => parseAsciiPcd(binaryHeader)).toThrow(/only ascii PCD is supported/i);
  });
});
```

Run: `pnpm --filter @hdmap/asset-worker run test -- pcdParser`
Expected: FAIL(`pcdParser.ts` 不存在)。

- [ ] **Step 4: 实现 `pcdParser.ts`(GREEN)**

```typescript
/**
 * 极简 ASCII PCD 解析器,仅支持 M0 fixture 所需的 "x y z" 字段。
 * 不支持 binary/compressed DATA 段与除 x/y/z 外的字段 —— 真实点云转换交由后续
 * 引入 PDAL 等专业库处理,这里只是让分块/manifest 流程端到端跑通的最小实现。
 */
export function parseAsciiPcd(buffer: Buffer): Float32Array {
  const text = buffer.toString("utf-8");
  const lines = text.split("\n").map((line) => line.trim());

  const dataLineIndex = lines.findIndex((line) => line.startsWith("DATA"));
  if (dataLineIndex === -1) {
    throw new Error("Invalid PCD: missing DATA header");
  }
  const dataMode = lines[dataLineIndex]!.split(/\s+/)[1];
  if (dataMode !== "ascii") {
    throw new Error(`Invalid PCD: only ascii PCD is supported, got "${dataMode}"`);
  }

  const pointLines = lines
    .slice(dataLineIndex + 1)
    .filter((line) => line.length > 0);

  const points = new Float32Array(pointLines.length * 3);
  pointLines.forEach((line, i) => {
    const [x, y, z] = line.split(/\s+/).map(Number);
    points[i * 3] = x ?? 0;
    points[i * 3 + 1] = y ?? 0;
    points[i * 3 + 2] = z ?? 0;
  });

  return points;
}
```

- [ ] **Step 5: 运行测试验证通过**

Run: `pnpm --filter @hdmap/asset-worker run test -- pcdParser`
Expected: PASS。

- [ ] **Step 6: 写 `storageClient.ts`(S3/MinIO 客户端封装,无独立单测,由 Task 6 的集成测试覆盖)**

```typescript
import {
  GetObjectCommand,
  PutObjectCommand,
  S3Client,
} from "@aws-sdk/client-s3";

export interface StorageClientOptions {
  endpoint: string;
  accessKeyId: string;
  secretAccessKey: string;
  bucket: string;
  region?: string;
}

export class StorageClient {
  private readonly client: S3Client;
  private readonly bucket: string;

  constructor(options: StorageClientOptions) {
    this.bucket = options.bucket;
    this.client = new S3Client({
      endpoint: options.endpoint,
      region: options.region ?? "us-east-1",
      forcePathStyle: true,
      credentials: {
        accessKeyId: options.accessKeyId,
        secretAccessKey: options.secretAccessKey,
      },
    });
  }

  async getObject(key: string): Promise<Buffer> {
    const result = await this.client.send(
      new GetObjectCommand({ Bucket: this.bucket, Key: key }),
    );
    const chunks: Uint8Array[] = [];
    for await (const chunk of result.Body as AsyncIterable<Uint8Array>) {
      chunks.push(chunk);
    }
    return Buffer.concat(chunks);
  }

  async putObject(key: string, body: Buffer | Uint8Array, contentType: string): Promise<void> {
    await this.client.send(
      new PutObjectCommand({
        Bucket: this.bucket,
        Key: key,
        Body: body,
        ContentType: contentType,
      }),
    );
  }

  objectUri(key: string): string {
    return `s3://${this.bucket}/${key}`;
  }
}
```

- [ ] **Step 7: Commit**

```bash
git add services/asset-worker/src/pcdParser.ts services/asset-worker/src/storageClient.ts services/asset-worker/test/pcdParser.test.ts services/asset-worker/test/fixtures
git commit -m "feat(asset-worker): PCD 解析与 MinIO 存储客户端"
```

---

### Task 6: `/internal/process-asset` 端到端整合

**Files:**
- Create: `services/asset-worker/src/studioApiClient.ts`
- Create: `services/asset-worker/src/processAsset.ts`
- Modify: `services/asset-worker/src/server.ts`
- Create: `services/asset-worker/test/processAsset.integration.test.ts`
- Create: `services/asset-worker/.env.example`

**Interfaces:**
- Consumes: Task 4 `chunkPoints`、Task 5 `parseAsciiPcd`/`StorageClient`
- Produces: `POST /internal/process-asset` HTTP 端点 —— M0-5 计划的端到端夹具脚本直接调用此端点触发处理,是本计划交给 M0-5 的核心契约。

- [ ] **Step 1: 创建 `.env.example`**

```env
PORT=4000
STUDIO_API_URL=http://localhost:8080
MINIO_ENDPOINT=http://localhost:9000
MINIO_ACCESS_KEY=hdmap_minio
MINIO_SECRET_KEY=hdmap_minio_dev_password
MINIO_BUCKET=hdmap-point-cloud
```

- [ ] **Step 2: 写 `studioApiClient.ts`(TODO 标注的临时鉴权方式)**

```typescript
export interface StudioApiClientOptions {
  baseUrl: string;
}

export class StudioApiClient {
  private readonly baseUrl: string;
  private token: string | null = null;

  constructor(options: StudioApiClientOptions) {
    this.baseUrl = options.baseUrl;
  }

  // TODO(M3): 替换为服务间 mTLS 或 OAuth2 client-credentials。
  // M0 阶段 asset-worker 复用 studio-api 的 dev-only token 签发端点自证 SYSTEM_WORKER 身份。
  async ensureToken(): Promise<string> {
    if (this.token) {
      return this.token;
    }
    const response = await fetch(`${this.baseUrl}/api/v1/dev/tokens`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ subject: "asset-worker", roles: ["SYSTEM_WORKER"] }),
    });
    if (!response.ok) {
      throw new Error(`Failed to obtain dev token: ${response.status}`);
    }
    const body = (await response.json()) as { token: string };
    this.token = body.token;
    return this.token;
  }

  async updateAssetManifest(assetId: string, manifestUri: string): Promise<void> {
    const token = await this.ensureToken();
    const response = await fetch(
      `${this.baseUrl}/api/v1/gateway/assets/${assetId}/manifest`,
      {
        method: "PATCH",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ manifestUri }),
      },
    );
    if (!response.ok) {
      throw new Error(`Failed to update asset manifest: ${response.status}`);
    }
  }
}
```

- [ ] **Step 3: 写 `processAsset.ts`(核心编排逻辑)**

```typescript
import { createHash } from "node:crypto";
import type { ChunkManifest } from "@hdmap/contracts";
import { chunkPoints } from "./chunking.js";
import { parseAsciiPcd } from "./pcdParser.js";
import type { StorageClient } from "./storageClient.js";
import type { StudioApiClient } from "./studioApiClient.js";

export interface ProcessAssetRequest {
  assetId: string;
  rawObjectKey: string;
  trajectoryObjectKey: string;
  expectedSha256: string;
  srid: number;
  origin: { srid: number; x: number; y: number; z: number };
  cellSizeMeters?: number;
}

export interface ProcessAssetDeps {
  storage: StorageClient;
  studioApi: StudioApiClient;
}

export class Sha256MismatchError extends Error {
  constructor(expected: string, actual: string) {
    super(`sha256 mismatch: expected ${expected}, got ${actual}`);
  }
}

export async function processAsset(
  request: ProcessAssetRequest,
  deps: ProcessAssetDeps,
): Promise<ChunkManifest> {
  const rawBuffer = await deps.storage.getObject(request.rawObjectKey);

  const actualSha256 = createHash("sha256").update(rawBuffer).digest("hex");
  if (actualSha256 !== request.expectedSha256) {
    throw new Sha256MismatchError(request.expectedSha256, actualSha256);
  }

  const points = parseAsciiPcd(rawBuffer);
  const chunks = chunkPoints(points, request.cellSizeMeters ?? 10);

  const trajectoryBuffer = await deps.storage.getObject(request.trajectoryObjectKey);
  const trajectory = JSON.parse(trajectoryBuffer.toString("utf-8"));

  const chunkDescriptors = await Promise.all(
    chunks.map(async (chunk) => {
      const key = `manifests/${request.assetId}/${chunk.chunkId}.bin`;
      await deps.storage.putObject(
        key,
        Buffer.from(chunk.points.buffer, chunk.points.byteOffset, chunk.points.byteLength),
        "application/octet-stream",
      );
      return {
        chunkId: chunk.chunkId,
        lod: chunk.lod,
        boundingBox: chunk.boundingBox,
        pointCount: chunk.pointCount,
        uri: deps.storage.objectUri(key),
      };
    }),
  );

  const manifest: ChunkManifest = {
    pointCloudAssetId: request.assetId,
    srid: request.srid,
    origin: request.origin,
    chunks: chunkDescriptors,
    trajectory,
  };

  const manifestKey = `manifests/${request.assetId}/manifest.json`;
  await deps.storage.putObject(
    manifestKey,
    Buffer.from(JSON.stringify(manifest), "utf-8"),
    "application/json",
  );
  const manifestUri = deps.storage.objectUri(manifestKey);

  await deps.studioApi.updateAssetManifest(request.assetId, manifestUri);

  return manifest;
}
```

- [ ] **Step 4: 修改 `server.ts` 挂载路由**

```typescript
import Fastify from "fastify";
import { StorageClient } from "./storageClient.js";
import { StudioApiClient } from "./studioApiClient.js";
import { processAsset, Sha256MismatchError, type ProcessAssetRequest } from "./processAsset.js";

export function buildServer() {
  const app = Fastify({ logger: true });

  const storage = new StorageClient({
    endpoint: process.env.MINIO_ENDPOINT ?? "http://localhost:9000",
    accessKeyId: process.env.MINIO_ACCESS_KEY ?? "hdmap_minio",
    secretAccessKey: process.env.MINIO_SECRET_KEY ?? "hdmap_minio_dev_password",
    bucket: process.env.MINIO_BUCKET ?? "hdmap-point-cloud",
  });
  const studioApi = new StudioApiClient({
    baseUrl: process.env.STUDIO_API_URL ?? "http://localhost:8080",
  });

  app.get("/health", async () => ({ status: "UP" }));

  app.post<{ Body: ProcessAssetRequest }>("/internal/process-asset", async (request, reply) => {
    try {
      const manifest = await processAsset(request.body, { storage, studioApi });
      return reply.status(200).send(manifest);
    } catch (error) {
      if (error instanceof Sha256MismatchError) {
        return reply.status(400).send({ code: "ASSET_HASH_MISMATCH", message: error.message });
      }
      request.log.error(error);
      return reply.status(500).send({ code: "INTERNAL_ERROR", message: "processing failed" });
    }
  });

  return app;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const app = buildServer();
  app.listen({ port: Number(process.env.PORT ?? 4000), host: "0.0.0.0" });
}
```

- [ ] **Step 5: 写失败的集成测试(RED),使用 testcontainers 起真实 MinIO**

```typescript
import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { StorageClient } from "../src/storageClient.js";
import { StudioApiClient } from "../src/studioApiClient.js";
import { processAsset } from "../src/processAsset.js";

let minioContainer: StartedTestContainer;
let storage: StorageClient;

beforeAll(async () => {
  minioContainer = await new GenericContainer("minio/minio:RELEASE.2024-08-29T01-40-52Z")
    .withCommand(["server", "/data"])
    .withEnvironment({ MINIO_ROOT_USER: "test", MINIO_ROOT_PASSWORD: "test12345" })
    .withExposedPorts(9000)
    .start();

  const endpoint = `http://${minioContainer.getHost()}:${minioContainer.getMappedPort(9000)}`;
  storage = new StorageClient({
    endpoint,
    accessKeyId: "test",
    secretAccessKey: "test12345",
    bucket: "hdmap-point-cloud",
  });

  // 通过 AWS SDK 直接创建桶(MinIO 兼容 S3 CreateBucket)。
  const { S3Client, CreateBucketCommand } = await import("@aws-sdk/client-s3");
  const admin = new S3Client({
    endpoint,
    region: "us-east-1",
    forcePathStyle: true,
    credentials: { accessKeyId: "test", secretAccessKey: "test12345" },
  });
  await admin.send(new CreateBucketCommand({ Bucket: "hdmap-point-cloud" }));

  const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
  const trajectoryPath = fileURLToPath(new URL("./fixtures/tiny-trajectory.json", import.meta.url));
  await storage.putObject("raw/tiny-cube.pcd", readFileSync(pcdPath), "text/plain");
  await storage.putObject(
    "raw/tiny-trajectory.json", readFileSync(trajectoryPath), "application/json",
  );
}, 120_000);

afterAll(async () => {
  await minioContainer.stop();
});

describe("processAsset", () => {
  it("uploads chunks + manifest and calls back studioApi with manifestUri", async () => {
    const { createHash } = await import("node:crypto");
    const pcdPath = fileURLToPath(new URL("./fixtures/tiny-cube.pcd", import.meta.url));
    const expectedSha256 = createHash("sha256").update(readFileSync(pcdPath)).digest("hex");

    const updateAssetManifest = vi.fn().mockResolvedValue(undefined);
    const fakeStudioApi = { updateAssetManifest } as unknown as StudioApiClient;

    const manifest = await processAsset(
      {
        assetId: "asset-1",
        rawObjectKey: "raw/tiny-cube.pcd",
        trajectoryObjectKey: "raw/tiny-trajectory.json",
        expectedSha256,
        srid: 4547,
        origin: { srid: 4547, x: 0, y: 0, z: 0 },
      },
      { storage, studioApi: fakeStudioApi },
    );

    expect(manifest.chunks.length).toBeGreaterThan(0);
    expect(manifest.trajectory).toHaveLength(2);
    expect(updateAssetManifest).toHaveBeenCalledWith(
      "asset-1",
      "s3://hdmap-point-cloud/manifests/asset-1/manifest.json",
    );

    const manifestBytes = await storage.getObject("manifests/asset-1/manifest.json");
    const persisted = JSON.parse(manifestBytes.toString("utf-8"));
    expect(persisted.chunks.length).toBe(manifest.chunks.length);
  });

  it("rejects when raw object sha256 does not match expectation", async () => {
    await expect(
      processAsset(
        {
          assetId: "asset-2",
          rawObjectKey: "raw/tiny-cube.pcd",
          trajectoryObjectKey: "raw/tiny-trajectory.json",
          expectedSha256: "0".repeat(64),
          srid: 4547,
          origin: { srid: 4547, x: 0, y: 0, z: 0 },
        },
        { storage, studioApi: { updateAssetManifest: vi.fn() } as unknown as StudioApiClient },
      ),
    ).rejects.toThrow(/sha256 mismatch/i);
  });
});
```

Run(实现 Step 1-4 之前): `pnpm --filter @hdmap/asset-worker run test -- processAsset.integration`
Expected: FAIL(模块不存在)。

- [ ] **Step 6: 运行验证通过(GREEN)**

Run: `pnpm --filter @hdmap/asset-worker run test`
Expected: 全部测试(chunking、pcdParser、processAsset.integration)PASS。此步骤需要本机可用的 Docker(testcontainers 依赖)。

- [ ] **Step 7: Commit**

```bash
git add services/asset-worker/src services/asset-worker/test/processAsset.integration.test.ts services/asset-worker/.env.example
git commit -m "feat(asset-worker): 实现 /internal/process-asset 端到端分块与回调"
```

---

### Task 7: docker-compose 接入 asset-worker

**Files:**
- Modify: `infra/compose/docker-compose.yml`
- Create: `services/asset-worker/Dockerfile`

**Interfaces:**
- Consumes: Task 1-6 完整的 `asset-worker` 应用
- Produces: `asset-worker` 服务名(端口 4000),供 M0-5 端到端夹具脚本从宿主机或同网络容器调用 `/internal/process-asset`。

- [ ] **Step 1: 补齐 `studio-api` 服务块缺失的 MinIO 环境变量**

[[2026-08-06-m0-db-studio-api]] Task 5 写入的 `studio-api` 服务块没有配置 MinIO——在其 `environment:` 下追加(与 Task 2 的 `minio.endpoint`/`minio.public-endpoint` 两个配置项对应):

```yaml
      MINIO_ENDPOINT: http://minio:9000
      MINIO_PUBLIC_ENDPOINT: http://localhost:9000
      MINIO_ROOT_USER: ${MINIO_ROOT_USER}
      MINIO_ROOT_PASSWORD: ${MINIO_ROOT_PASSWORD}
      MINIO_BUCKET: ${MINIO_BUCKET}
```

`MINIO_ENDPOINT` 用容器间 DNS 名 `minio`,因为 studio-api 进程要用它真正连接、读取 manifest.json;`MINIO_PUBLIC_ENDPOINT` 用宿主机映射端口 `localhost:9000`,因为它只用来生成预签名 URL 字符串(纯本地签名运算,不需要真实连通),而这个字符串最终要被浏览器直接访问。同时给 `studio-api` 服务块补上 `depends_on: minio: condition: service_healthy`。

- [ ] **Step 2: 创建 `services/asset-worker/Dockerfile`**

```dockerfile
FROM node:20-slim AS build
WORKDIR /workspace
COPY pnpm-workspace.yaml package.json ./
COPY packages/contracts packages/contracts
COPY services/asset-worker services/asset-worker
RUN corepack enable && corepack prepare pnpm@9.12.0 --activate
RUN pnpm install --frozen-lockfile=false
RUN pnpm --filter @hdmap/contracts run generate
RUN pnpm --filter @hdmap/asset-worker run build

FROM node:20-slim
WORKDIR /app
COPY --from=build /workspace/services/asset-worker/dist ./dist
COPY --from=build /workspace/services/asset-worker/node_modules ./node_modules
COPY --from=build /workspace/services/asset-worker/package.json ./package.json
EXPOSE 4000
CMD ["node", "dist/server.js"]
```

- [ ] **Step 3: 在 `infra/compose/docker-compose.yml` 追加 `asset-worker` 服务块**

```yaml
  asset-worker:
    build:
      context: ../..
      dockerfile: services/asset-worker/Dockerfile
    environment:
      PORT: 4000
      STUDIO_API_URL: http://studio-api:8080
      MINIO_ENDPOINT: http://minio:9000
      MINIO_ACCESS_KEY: ${MINIO_ROOT_USER}
      MINIO_SECRET_KEY: ${MINIO_ROOT_PASSWORD}
      MINIO_BUCKET: ${MINIO_BUCKET}
    ports:
      - "4000:4000"
    depends_on:
      minio:
        condition: service_healthy
      studio-api:
        condition: service_healthy
    healthcheck:
      test: ["CMD", "wget", "-qO-", "http://localhost:4000/health"]
      interval: 5s
      timeout: 5s
      retries: 10
```

- [ ] **Step 4: 验证整栈启动**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
```
等待启动后: `curl -sf http://localhost:4000/health`
Expected: `{"status":"UP"}`。

Run(清理): `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 5: Commit**

```bash
git add infra/compose/docker-compose.yml services/asset-worker/Dockerfile
git commit -m "feat(infra): asset-worker 接入 Docker Compose,补齐 studio-api 的 MinIO 双端点配置"
```

---

## 完成后交给下一个计划的契约

- `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 现在是**完整可用**的只读端点,返回值中每个 `chunk.uri` 已是短时预签名 URL,`M0-4`(前端)可以直接 `fetch` 该 URL 拿到 `application/octet-stream` 格式的 `Float32Array` 二进制(按 `x,y,z,x,y,z...` 交错排列)。
- manifest 未就绪时该端点返回 `409` + `code: MANIFEST_NOT_READY`,前端 `point-cloud-runtime` 需要实现指数退避轮询(M0 未接入 WebSocket,`revision.saved` 等事件推送留待 M1)。
- `POST http://asset-worker:4000/internal/process-asset` 的请求体字段(`assetId`/`rawObjectKey`/`trajectoryObjectKey`/`expectedSha256`/`srid`/`origin`/`cellSizeMeters?`)是 `M0-5` 端到端夹具脚本编排整条链路时必须遵守的契约。
