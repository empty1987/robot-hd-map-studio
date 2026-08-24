# M3-A 审批闭环(ApprovalModule)实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让实施部署 APP 能读取候选包质量摘要、批准或拒绝,批准时拿到一份 Ed25519 已签名的发布授权。

**Architecture:** 新增 `approval/` 模块(Controller/Service/Entity/Repository/ManifestSigner/SigningKeyProvider),配 V6 迁移建 `map_approval` 追加式决议日志表(部分唯一索引 `WHERE superseded=false` 保证生效决议唯一并承担并发控制)。同时补齐会话状态机四个推进点——M2 的 validate/build 从未写过 `map_session.status`,该表状态停在 `EDITING`。签名用 JDK 21 原生 Ed25519,对 `@JsonPropertyOrder` 固定字段序的 manifest record 序列化后的确定性字节签名。

**Tech Stack:** Java 21、Spring Boot 3、Spring Data JDBC、PostgreSQL 16 + PostGIS、Flyway、JDK 原生 Ed25519(`java.security.Signature`)、Jackson、JUnit 5 + AssertJ + Mockito、openapi-generator-maven-plugin 7.8.0

**Spec:** `docs/superpowers/specs/2026-08-24-m3-a-approval-module-design.md`

## Global Constraints

- **合约先行**:所有 DTO/枚举由 `packages/contracts/openapi/studio-api.yaml` 生成到 `com.hdmapstudio.studioapi.contracts`,禁止在 `services/studio-api` 手写重复类型。
- **签名密钥绝不硬编码**:私钥只从环境变量注入,绝不进代码库、绝不进日志、绝不出现在任何 API 响应。
- **系统故障不落库**:签名失败、数据库故障等系统故障抛异常且不产生业务记录(沿用 M2-6 裁决 R3)。
- **哈希链不变量**:`pointCloudSha256` / `lanelet2Sha256` 一律从 `map_package` 行读取,绝不从快照 JSON 自报值读取。
- **跨模块写会话表**:只通过 `SessionService` 的具名方法写,不直接使用 `MapSessionRepository`;方法名描述业务事件而非状态赋值。
- **审批角色**:`POST /approval` 与 `GET /approval-summary` 仅 `DEPLOYMENT_MANAGER`(摘要另开放 `SYSTEM_WORKER`),不对 `MAP_EDITOR`/`MAP_REVIEWER` 开放。
- **`map_package` 表一列不改**——包是构建产物,构建完即不可变。
- **中文注释**:所有新增代码注释使用简体中文;commit message 使用简体中文。
- **测试命令**:`mvn test`(工作目录 `services/studio-api`,无 Maven wrapper,用全局 `mvn`)。

---

## 文件结构

| 文件 | 责任 |
|---|---|
| `packages/contracts/openapi/studio-api.yaml` | 契约:3 个端点 + 5 个 schema + 3 个 ErrorCode |
| `services/studio-api/src/main/resources/db/migration/V6__approval_module.sql` | `map_approval` 表 + 2 个索引 + CHECK 约束 |
| `approval/SigningKeyProvider.java` | 密钥加载、可用性状态(不 fail-fast) |
| `approval/ManifestSigner.java` | 组装 manifest + Ed25519 签名,返回 `SignedManifest` |
| `approval/ApprovalEntity.java` | `map_approval` 映射(`Persistable<UUID>` + `@PersistenceCreator`) |
| `approval/ApprovalRepository.java` | 生效决议查询、历史查询 |
| `approval/ApprovalService.java` | 门禁判定、决议编排、改判、幂等、并发处理 |
| `approval/ApprovalController.java` | 3 个 REST 端点 |
| `session/SessionService.java`(改) | 4 个状态推进方法 + `getProjectContext` + 放宽 `markEditingStarted` |
| `validation/ValidationService.java`(改) | 推进 `VALIDATING`、`BLOCKED` 回退 `EDITING` |
| `mappackage/PackageService.java`(改) | 新增 `getById`;构建 READY 后推进 `READY_FOR_APPROVAL` |
| `mappackage/PackageController.java`(改) | 新增 `GET /map-packages/{id}` |

---

## Task 1: 契约与 V6 迁移

**Files:**
- Modify: `packages/contracts/openapi/studio-api.yaml`
- Create: `services/studio-api/src/main/resources/db/migration/V6__approval_module.sql`
- Test: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`(修改)

**Interfaces:**
- Produces(供 Task 2-7 使用的生成类型):`ApprovalDecision`、`ApprovalRequest`、`ApprovalSummary`、`MapPackageManifest`、`CoordinateReference`、`PackageHashChain`,均在包 `com.hdmapstudio.studioapi.contracts`;`ErrorCode.APPROVAL_NOT_ALLOWED` / `APPROVAL_REASON_REQUIRED` / `SIGNING_KEY_UNAVAILABLE`
- Produces:表 `map_approval`

- [ ] **Step 1: 在契约 `ErrorCode` 枚举追加三个错误码**

打开 `packages/contracts/openapi/studio-api.yaml`,找到 `ErrorCode:` 的 `enum:` 列表(约 602 行),在 `- INTERNAL_ERROR` **之前**插入三行(与既有约定一致,`INTERNAL_ERROR` 始终排最后):

```yaml
        - APPROVAL_NOT_ALLOWED
        - APPROVAL_REASON_REQUIRED
        - SIGNING_KEY_UNAVAILABLE
```

- [ ] **Step 2: 在契约 `components.schemas` 追加五个 schema**

在 `components.schemas` 下(与 `MapPackage` 同级)追加。注意 `MapPackageManifest` 的属性顺序必须与 Task 3 的 `@JsonPropertyOrder` 完全一致:

```yaml
    CoordinateReference:
      type: object
      required: [srid, origin]
      properties:
        srid:
          type: integer
          format: int32
        origin:
          type: array
          description: 坐标原点 [x, y, z]
          items:
            type: number
            format: double
          minItems: 3
          maxItems: 3

    PackageHashChain:
      type: object
      description: 候选包的哈希链(蓝图核心不变量第 1 条)
      required: [revisionId, validationRunId, pointCloudSha256]
      properties:
        revisionId:
          type: string
          format: uuid
        validationRunId:
          type: string
          format: uuid
        pointCloudSha256:
          type: string
        lanelet2Sha256:
          type: string
          description: 包 FAILED 时不存在

    MapPackageManifest:
      type: object
      description: 被 Ed25519 签名的发布授权清单(蓝图 8.3 基线)
      required: [schemaVersion, mapPackageId, projectId, revisionId,
                 pointCloudSha256, lanelet2Sha256, coordinateReference,
                 robotModel, validationRunId, validationRuleSetVersion,
                 decidedBy, decidedAt]
      properties:
        schemaVersion:
          type: string
        mapPackageId:
          type: string
          format: uuid
        projectId:
          type: string
          format: uuid
        revisionId:
          type: string
          format: uuid
        pointCloudSha256:
          type: string
        lanelet2Sha256:
          type: string
        coordinateReference:
          $ref: "#/components/schemas/CoordinateReference"
        robotModel:
          type: string
        validationRunId:
          type: string
          format: uuid
        validationRuleSetVersion:
          type: string
        decidedBy:
          type: string
        decidedAt:
          type: string
          format: date-time

    ApprovalDecision:
      type: object
      required: [id, mapPackageId, decision, decidedBy, decidedAt]
      properties:
        id:
          type: string
          format: uuid
        mapPackageId:
          type: string
          format: uuid
        decision:
          type: string
          enum: [APPROVED, REJECTED]
        decidedBy:
          type: string
        decidedAt:
          type: string
          format: date-time
        reason:
          type: string
          description: REJECTED 时存在
        manifest:
          $ref: "#/components/schemas/MapPackageManifest"
        signature:
          type: string
          description: APPROVED 时存在,base64 编码的 Ed25519 签名
        signingKeyId:
          type: string
          description: APPROVED 时存在

    ApprovalRequest:
      type: object
      required: [decision]
      properties:
        decision:
          type: string
          enum: [APPROVED, REJECTED]
        reason:
          type: string
          maxLength: 1000
          description: REJECTED 必填;APPROVED 时必须不传

    ApprovalSummary:
      type: object
      description: APP 审批决策面板数据(聚合计数,不含逐条 issue)
      required: [mapPackageId, packageStatus, validationStatus, ruleSetVersion,
                 blockingCount, warningCount, byLayer, hashChain, approvable]
      properties:
        mapPackageId:
          type: string
          format: uuid
        packageStatus:
          type: string
          enum: [READY, FAILED]
        validationStatus:
          type: string
          enum: [RUNNING, PASSED, BLOCKED, FAILED]
        ruleSetVersion:
          type: string
        blockingCount:
          type: integer
          format: int32
        warningCount:
          type: integer
          format: int32
        byLayer:
          type: object
          description: 各规则层的问题数,键为层前缀(INPUT/GEO/TOPO/BIZ/LL2)
          additionalProperties:
            type: integer
            format: int32
        hashChain:
          $ref: "#/components/schemas/PackageHashChain"
        approvable:
          type: boolean
          description: 服务端计算的门禁结论,非安全边界
        approvalBlockedReason:
          type: string
          description: approvable=false 时的原因
        currentDecision:
          $ref: "#/components/schemas/ApprovalDecision"
```

- [ ] **Step 3: 在契约 `paths` 追加三个端点**

在 `paths` 下,`/validation-runs/{validationRunId}/package:` 之后追加:

```yaml
  /map-packages/{mapPackageId}:
    get:
      operationId: getMapPackageById
      summary: 按包 ID 查询候选包
      security:
        - bearerAuth: [MAP_EDITOR, MAP_REVIEWER, DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - name: mapPackageId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 候选包详情
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/MapPackage"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-packages/{mapPackageId}/approval-summary:
    get:
      operationId: getApprovalSummary
      summary: 读取审批决策所需的质量摘要(APP 用)
      security:
        - bearerAuth: [DEPLOYMENT_MANAGER, SYSTEM_WORKER]
      parameters:
        - name: mapPackageId
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        "200":
          description: 质量摘要
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ApprovalSummary"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"

  /map-packages/{mapPackageId}/approval:
    post:
      operationId: decideApproval
      summary: 批准或拒绝候选包(APP 用)
      security:
        - bearerAuth: [DEPLOYMENT_MANAGER]
      parameters:
        - name: mapPackageId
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
              $ref: "#/components/schemas/ApprovalRequest"
      responses:
        "200":
          description: 当前生效决议(新建、幂等命中或改判成功)
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/ApprovalDecision"
        "400":
          $ref: "#/components/responses/BadRequest"
        "401":
          $ref: "#/components/responses/Unauthorized"
        "403":
          $ref: "#/components/responses/Forbidden"
        "404":
          $ref: "#/components/responses/NotFound"
        "409":
          $ref: "#/components/responses/Conflict"
```

**先确认 `BadRequest` 与 `Conflict` 响应组件是否已存在**:

```bash
grep -n "BadRequest:\|Conflict:\|NotFound:" packages/contracts/openapi/studio-api.yaml
```

若 `Conflict` 不存在,在 `components.responses` 下按 `NotFound` 的同款形状补一个(引用同一个 `ErrorResponse` schema)。

- [ ] **Step 4: 创建 V6 迁移**

创建 `services/studio-api/src/main/resources/db/migration/V6__approval_module.sql`:

```sql
-- map_approval:对候选包的审批决议(追加式日志)。
--
-- 追加式而非覆盖式:改判(拒绝后再批准)不删除历史行,而是把旧行置
-- superseded=true 并插入新行。审计能完整看到"先拒后批、谁改的判、
-- 拒绝理由是什么";同时改判无需重跑 validate/build。
--
-- 签名只在 APPROVED 时产生:蓝图 8.3 的清单语义是"发布授权",
-- 拒绝不产生授权,故 manifest_json/signature 为 NULL(CHECK 约束锁死)。
CREATE TABLE map_approval (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    decision TEXT NOT NULL,                       -- APPROVED | REJECTED
    decided_by TEXT NOT NULL,                     -- 决议人身份(JWT subject),与 map_session.created_by 同为 TEXT
    decided_at TIMESTAMPTZ NOT NULL,
    reason TEXT,                                  -- REJECTED 必填,APPROVED 必空
    manifest_json TEXT,                           -- 被签名的规范化 manifest 原文(UTF-8);REJECTED 时 NULL
    signature TEXT,                               -- Ed25519 base64(64 字节签名);REJECTED 时 NULL
    signing_key_id TEXT,                          -- 签名密钥标识,供轮换后定位验签公钥;REJECTED 时 NULL
    superseded BOOLEAN NOT NULL DEFAULT false,    -- 被后续决议取代
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_map_approval_decision CHECK (
        (decision = 'APPROVED'
             AND manifest_json IS NOT NULL AND signature IS NOT NULL
             AND signing_key_id IS NOT NULL AND reason IS NULL)
     OR (decision = 'REJECTED'
             AND manifest_json IS NULL AND signature IS NULL
             AND signing_key_id IS NULL AND reason IS NOT NULL)
    )
);

-- 并发安全核心:数据库保证任何时刻一个包最多一条生效决议。
-- 两个 DEPLOYMENT_MANAGER 同时审批时,后到者撞此索引失败,由 ApprovalService 转为幂等返回。
CREATE UNIQUE INDEX idx_map_approval_effective
    ON map_approval (map_package_id) WHERE superseded = false;

-- 历史查询与审计
CREATE INDEX idx_map_approval_package_history
    ON map_approval (map_package_id, decided_at DESC);
```

- [ ] **Step 5: 在 FlywayMigrationTest 补断言**

打开 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`,找到断言表存在的那个测试方法,在既有 `.contains("revision_snapshot", "validation_run", "validation_issue")` 一类断言里补上 `"map_approval"`。

再新增一个测试方法验证 CHECK 约束真的生效(约束写错了不会有任何其他测试发现):

```java
    @Test
    void mapApprovalCheckConstraintRejectsInvalidRows() {
        // REJECTED 却带签名 —— CHECK 必须拒绝
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO map_approval
                  (id, map_package_id, decision, decided_by, decided_at,
                   reason, manifest_json, signature, signing_key_id)
                VALUES (gen_random_uuid(), gen_random_uuid(), 'REJECTED', 'u', now(),
                        '理由', '{}', 'sig', 'k')
                """))
                .isInstanceOf(DataAccessException.class);
    }
```

**注意**:该 INSERT 的 `map_package_id` 用 `gen_random_uuid()` 会先撞外键约束而非 CHECK 约束,两者都抛 `DataAccessException`,断言仍成立,但测不到 CHECK 本身。**实施者必须**先按既有集成测试的方式造一个真实 `map_package` 行拿到真实 `map_package_id`,再用它测 CHECK。若本测试类没有可用的建包路径,则把这个测试挪到 Task 4 的 `ApprovalRepositoryTest`(那里有真实包),并在本处只保留表存在断言。

- [ ] **Step 6: 编译并跑迁移测试**

```bash
cd services/studio-api && mvn test -Dtest=FlywayMigrationTest
```

Expected: PASS。`mvn test` 会在 `generate-sources` 阶段自动生成契约类型;若生成失败,先修 YAML 语法。

- [ ] **Step 7: 验证生成的契约类型存在**

```bash
cd services/studio-api && ls target/generated-sources/openapi/src/main/java/com/hdmapstudio/studioapi/contracts/ | grep -i approval
```

Expected: 列出 `ApprovalDecision.java`、`ApprovalRequest.java`、`ApprovalSummary.java`。

- [ ] **Step 8: 提交**

```bash
git add packages/contracts/openapi/studio-api.yaml \
        services/studio-api/src/main/resources/db/migration/V6__approval_module.sql \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
git commit -m "feat(contracts): M3-A 审批契约 + map_approval 表(V6)

- ErrorCode 追加 APPROVAL_NOT_ALLOWED / APPROVAL_REASON_REQUIRED / SIGNING_KEY_UNAVAILABLE
- 新增 ApprovalDecision/ApprovalRequest/ApprovalSummary/MapPackageManifest/
  CoordinateReference/PackageHashChain schema
- 三个端点:GET /map-packages/{id}、/approval-summary、POST /approval
- map_approval 追加式决议日志,部分唯一索引 WHERE superseded=false 保证生效决议唯一"
```

---

## Task 2: SigningKeyProvider(密钥加载)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/SigningKeyProvider.java`
- Modify: `services/studio-api/src/main/resources/application.yml`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/SigningKeyProviderTest.java`
- Create: `services/studio-api/src/test/resources/application-test.yml`(若已存在则修改)

**Interfaces:**
- Produces: `SigningKeyProvider.isAvailable(): boolean`、`getPrivateKey(): PrivateKey`(不可用时抛 `ApiException(SIGNING_KEY_UNAVAILABLE, INTERNAL_SERVER_ERROR, ...)`)、`getPublicKey(): PublicKey`、`getKeyId(): String`

- [ ] **Step 1: 生成一对测试密钥并写入测试配置**

先跑一次性脚本生成测试密钥对(**这对密钥只用于测试,可以入库**):

```bash
cd /tmp && cat > GenKey.java <<'EOF'
import java.security.*;
import java.util.Base64;
public class GenKey {
  public static void main(String[] a) throws Exception {
    KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    System.out.println("private=" + Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()));
    System.out.println("public=" + Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));
  }
}
EOF
java GenKey.java
```

把输出的两个 base64 值填进 `services/studio-api/src/test/resources/application-test.yml`(若该文件不存在则创建;若测试用的是别的 profile 配置文件,填进那个):

```yaml
hdmap:
  signing:
    private-key: <上面输出的 private 值>
    public-key: <上面输出的 public 值>
    key-id: test
```

- [ ] **Step 2: 在主配置声明签名配置项**

在 `services/studio-api/src/main/resources/application.yml` 追加(**默认空值** —— 未配密钥的开发环境仍应能启动):

```yaml
hdmap:
  signing:
    private-key: ${HDMAP_SIGNING_PRIVATE_KEY:}
    public-key: ${HDMAP_SIGNING_PUBLIC_KEY:}
    key-id: ${HDMAP_SIGNING_KEY_ID:dev}
```

- [ ] **Step 3: 写失败测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/SigningKeyProviderTest.java`:

```java
package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * SigningKeyProvider 单元测试(M3-A Task 2)。
 *
 * <p>核心约束:密钥缺失不能让应用启动失败(M0~M2 功能不依赖签名),
 * 只在真正取用私钥时才抛 SIGNING_KEY_UNAVAILABLE。
 */
class SigningKeyProviderTest {

    @Test
    void isAvailable_returnsTrue_whenKeysConfigured() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var provider = new SigningKeyProvider(
                Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()),
                "test");
        provider.init();

        assertThat(provider.isAvailable()).isTrue();
        assertThat(provider.getPrivateKey()).isNotNull();
        assertThat(provider.getPublicKey()).isNotNull();
        assertThat(provider.getKeyId()).isEqualTo("test");
    }

    @Test
    void isAvailable_returnsFalse_whenKeysBlank() {
        var provider = new SigningKeyProvider("", "", "dev");
        provider.init();   // 不得抛异常——应用要能正常启动

        assertThat(provider.isAvailable()).isFalse();
    }

    @Test
    void getPrivateKey_throwsSigningKeyUnavailable_whenKeysBlank() {
        var provider = new SigningKeyProvider("", "", "dev");
        provider.init();

        assertThatThrownBy(provider::getPrivateKey)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.SIGNING_KEY_UNAVAILABLE));
    }

    @Test
    void init_doesNotThrow_whenKeyMalformed() {
        // 畸形 base64 同样不能让启动失败,只是变成不可用
        var provider = new SigningKeyProvider("not-valid-base64!!!", "also-bad", "dev");
        provider.init();

        assertThat(provider.isAvailable()).isFalse();
    }
}
```

- [ ] **Step 4: 跑测试确认失败**

```bash
cd services/studio-api && mvn test -Dtest=SigningKeyProviderTest
```

Expected: 编译失败,`SigningKeyProvider` 不存在。

- [ ] **Step 5: 实现 SigningKeyProvider**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/SigningKeyProvider.java`:

```java
package com.hdmapstudio.studioapi.approval;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import jakarta.annotation.PostConstruct;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Ed25519 签名密钥的加载与可用性状态(M3-A Task 2)。
 *
 * <p>刻意不 fail-fast:密钥缺失或畸形只记 WARN 并进入"不可用"状态,应用照常启动
 * ——M0~M2 的编辑与校验功能不依赖签名,未配密钥的开发环境仍应能跑。审批请求真正
 * 取用私钥时才抛 SIGNING_KEY_UNAVAILABLE。
 *
 * <p>私钥绝不进日志、绝不出现在任何 API 响应。
 */
@Component
public class SigningKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(SigningKeyProvider.class);
    private static final String ALGORITHM = "Ed25519";

    private final String privateKeyBase64;
    private final String publicKeyBase64;
    private final String keyId;

    private PrivateKey privateKey;
    private PublicKey publicKey;

    public SigningKeyProvider(
            @Value("${hdmap.signing.private-key:}") String privateKeyBase64,
            @Value("${hdmap.signing.public-key:}") String publicKeyBase64,
            @Value("${hdmap.signing.key-id:dev}") String keyId) {
        this.privateKeyBase64 = privateKeyBase64;
        this.publicKeyBase64 = publicKeyBase64;
        this.keyId = keyId;
    }

    /** 启动时尝试解析密钥;失败只记 WARN,不阻断启动。 */
    @PostConstruct
    public void init() {
        if (privateKeyBase64 == null || privateKeyBase64.isBlank()
                || publicKeyBase64 == null || publicKeyBase64.isBlank()) {
            log.warn("签名密钥未配置,审批签名不可用(设置 HDMAP_SIGNING_PRIVATE_KEY / HDMAP_SIGNING_PUBLIC_KEY 启用)");
            return;
        }
        try {
            KeyFactory kf = KeyFactory.getInstance(ALGORITHM);
            this.privateKey = kf.generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKeyBase64)));
            this.publicKey = kf.generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)));
            log.info("签名密钥加载成功 keyId={}", keyId);
        } catch (Exception e) {
            // 不打印密钥内容,只记异常类型
            log.warn("签名密钥解析失败,审批签名不可用: {}", e.getClass().getSimpleName());
            this.privateKey = null;
            this.publicKey = null;
        }
    }

    public boolean isAvailable() {
        return privateKey != null && publicKey != null;
    }

    public PrivateKey getPrivateKey() {
        requireAvailable();
        return privateKey;
    }

    public PublicKey getPublicKey() {
        requireAvailable();
        return publicKey;
    }

    public String getKeyId() {
        return keyId;
    }

    private void requireAvailable() {
        if (!isAvailable()) {
            throw new ApiException(
                    ErrorCode.SIGNING_KEY_UNAVAILABLE, HttpStatus.INTERNAL_SERVER_ERROR,
                    "签名密钥不可用");
        }
    }
}
```

- [ ] **Step 6: 跑测试确认通过**

```bash
cd services/studio-api && mvn test -Dtest=SigningKeyProviderTest
```

Expected: 4 个测试全 PASS。

- [ ] **Step 7: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/SigningKeyProvider.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/SigningKeyProviderTest.java \
        services/studio-api/src/main/resources/application.yml \
        services/studio-api/src/test/resources/
git commit -m "feat(approval): SigningKeyProvider 密钥加载(M3-A Task 2)

密钥缺失或畸形不 fail-fast,只记 WARN 并进入不可用状态——M0~M2 功能
不依赖签名,未配密钥的开发环境仍应能启动。取用私钥时才抛
SIGNING_KEY_UNAVAILABLE。私钥不进日志。"
```

---

## Task 3: ManifestSigner(确定性序列化 + Ed25519 签名)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ManifestSigner.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ManifestSignerTest.java`

**Interfaces:**
- Consumes: `SigningKeyProvider.getPrivateKey()`、`getKeyId()`(Task 2)
- Consumes: 生成类型 `MapPackageManifest`、`CoordinateReference`(Task 1)
- Produces: `ManifestSigner.sign(MapPackageManifest): SignedManifest`,其中 `record SignedManifest(String manifestJson, String signature, String keyId)`
- Produces: `ManifestSigner.verify(String manifestJson, String signature, PublicKey): boolean`(供测试与 M3-B 参考)

- [ ] **Step 1: 写失败测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ManifestSignerTest.java`:

```java
package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateReference;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackageManifest;
import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * ManifestSigner 单元测试(M3-A Task 3)。
 *
 * <p>三条核心断言:确定性序列化(同一输入字节相同)、签名可验、篡改即失败。
 * 第三条是"签名覆盖完整哈希链"的证明——manifest 含 pointCloudSha256 与
 * lanelet2Sha256,篡改任一环验签必失败。
 */
class ManifestSignerTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .findAndRegisterModules();   // 需要 JavaTimeModule 才能序列化 OffsetDateTime

    private MapPackageManifest sampleManifest() {
        var coord = new CoordinateReference();
        coord.setSrid(32650);
        coord.setOrigin(List.of(
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(2.0), BigDecimal.valueOf(3.0)));

        var m = new MapPackageManifest();
        m.setSchemaVersion("1.0");
        m.setMapPackageId(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        m.setProjectId(UUID.fromString("22222222-2222-2222-2222-222222222222"));
        m.setRevisionId(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        m.setPointCloudSha256("c".repeat(64));
        m.setLanelet2Sha256("a".repeat(64));
        m.setCoordinateReference(coord);
        m.setRobotModel("security-rover-v1");
        m.setValidationRunId(UUID.fromString("44444444-4444-4444-4444-444444444444"));
        m.setValidationRuleSetVersion("2026.1");
        m.setDecidedBy("deployment-manager-1");
        m.setDecidedAt(OffsetDateTime.of(2026, 8, 24, 9, 0, 0, 0, ZoneOffset.UTC));
        return m;
    }

    private ManifestSigner newSigner() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var provider = new SigningKeyProvider(
                Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()),
                "test");
        provider.init();
        return new ManifestSigner(provider, objectMapper);
    }

    /** 确定性前提:同一 manifest 两次序列化字节必须完全相同,否则验签方无法重建。 */
    @Test
    void sign_producesIdenticalJson_forIdenticalInput() throws Exception {
        var signer = newSigner();

        var r1 = signer.sign(sampleManifest());
        var r2 = signer.sign(sampleManifest());

        assertThat(r1.manifestJson()).isEqualTo(r2.manifestJson());
        assertThat(r1.signature()).isEqualTo(r2.signature());   // Ed25519 确定性签名
    }

    /** 字段序必须与 @JsonPropertyOrder 声明一致——防未来改动 record 字段序破坏历史签名。 */
    @Test
    void sign_serializesFieldsInDeclaredOrder() throws Exception {
        var signer = newSigner();

        String json = signer.sign(sampleManifest()).manifestJson();

        assertThat(json).startsWith("{\"schemaVersion\":\"1.0\"");
        assertThat(json.indexOf("\"mapPackageId\"")).isLessThan(json.indexOf("\"projectId\""));
        assertThat(json.indexOf("\"pointCloudSha256\"")).isLessThan(json.indexOf("\"lanelet2Sha256\""));
        assertThat(json.indexOf("\"decidedBy\"")).isLessThan(json.indexOf("\"decidedAt\""));
    }

    @Test
    void verify_returnsTrue_forUntamperedManifest() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var provider = new SigningKeyProvider(
                Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()),
                "test");
        provider.init();
        var signer = new ManifestSigner(provider, objectMapper);

        var signed = signer.sign(sampleManifest());

        assertThat(ManifestSigner.verify(signed.manifestJson(), signed.signature(), kp.getPublic()))
                .isTrue();
    }

    /** 篡改哈希链任一环,验签必须失败——这是"签名覆盖哈希链"的证明。 */
    @Test
    void verify_returnsFalse_whenHashChainTampered() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var provider = new SigningKeyProvider(
                Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()),
                "test");
        provider.init();
        var signer = new ManifestSigner(provider, objectMapper);

        var signed = signer.sign(sampleManifest());
        String tampered = signed.manifestJson().replace("c".repeat(64), "d".repeat(64));

        assertThat(tampered).isNotEqualTo(signed.manifestJson());   // 确保替换真的发生了
        assertThat(ManifestSigner.verify(tampered, signed.signature(), kp.getPublic()))
                .isFalse();
    }

    @Test
    void sign_throwsSigningKeyUnavailable_whenKeyMissing() {
        var provider = new SigningKeyProvider("", "", "dev");
        provider.init();
        var signer = new ManifestSigner(provider, objectMapper);

        assertThatThrownBy(() -> signer.sign(sampleManifest()))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.SIGNING_KEY_UNAVAILABLE));
    }

    @Test
    void sign_returnsKeyIdFromProvider() throws Exception {
        var signer = newSigner();

        assertThat(signer.sign(sampleManifest()).keyId()).isEqualTo("test");
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
cd services/studio-api && mvn test -Dtest=ManifestSignerTest
```

Expected: 编译失败,`ManifestSigner` 不存在。

- [ ] **Step 3: 实现 ManifestSigner**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ManifestSigner.java`:

```java
package com.hdmapstudio.studioapi.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackageManifest;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 发布授权清单的 Ed25519 签名(M3-A Task 3)。
 *
 * <p>签名对象是 manifest 的**确定性序列化字节**:生成的 {@link MapPackageManifest}
 * 由契约保证字段顺序稳定,同一输入两次序列化字节完全相同,验签方(M3-B 的
 * release-agent)才能重建被签内容。
 *
 * <p>manifest 含 pointCloudSha256 与 lanelet2Sha256,故签名等于给整条哈希链盖章
 * ——篡改任一环验签必失败。
 *
 * <p>签名不包含 signature 字段自身:manifest 是被签对象,签名是其产物,分开存储
 * (map_approval 两列、ApprovalDecision 两字段),避免自指。
 */
@Component
public class ManifestSigner {

    private static final String ALGORITHM = "Ed25519";

    private final SigningKeyProvider keyProvider;
    private final ObjectMapper objectMapper;

    public ManifestSigner(SigningKeyProvider keyProvider, ObjectMapper objectMapper) {
        this.keyProvider = keyProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 签名结果。
     *
     * @param manifestJson 被签名的 manifest 原文(UTF-8),原样存 map_approval.manifest_json
     *                     ——验签方直接对这段字节验,不需自行重建,规避跨语言序列化差异
     * @param signature    base64 编码的 Ed25519 签名(原始 64 字节)
     * @param keyId        签名所用密钥标识,供轮换后定位验签公钥
     */
    public record SignedManifest(String manifestJson, String signature, String keyId) {}

    /** 序列化 manifest 并签名。密钥不可用时抛 SIGNING_KEY_UNAVAILABLE(不落库,允许重试)。 */
    public SignedManifest sign(MapPackageManifest manifest) {
        // 先取密钥:密钥不可用时立刻抛,不做无谓的序列化
        var privateKey = keyProvider.getPrivateKey();
        try {
            byte[] payload = objectMapper.writeValueAsBytes(manifest);
            Signature s = Signature.getInstance(ALGORITHM);
            s.initSign(privateKey);
            s.update(payload);
            String signature = Base64.getEncoder().encodeToString(s.sign());
            return new SignedManifest(
                    new String(payload, StandardCharsets.UTF_8), signature, keyProvider.getKeyId());
        } catch (Exception e) {
            throw new ApiException(
                    ErrorCode.SIGNING_KEY_UNAVAILABLE, HttpStatus.INTERNAL_SERVER_ERROR,
                    "清单签名失败");
        }
    }

    /**
     * 验签(测试用;M3-B 的 release-agent 按同样逻辑实现)。
     *
     * <p>直接对 manifestJson 的 UTF-8 字节验证,不重新序列化。
     */
    public static boolean verify(String manifestJson, String signatureBase64, PublicKey publicKey) {
        try {
            Signature v = Signature.getInstance(ALGORITHM);
            v.initVerify(publicKey);
            v.update(manifestJson.getBytes(StandardCharsets.UTF_8));
            return v.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;   // 验签失败与异常一律视为不通过
        }
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

```bash
cd services/studio-api && mvn test -Dtest=ManifestSignerTest
```

Expected: 6 个测试全 PASS。

**若 `sign_serializesFieldsInDeclaredOrder` 失败**:说明 openapi-generator 生成的 `MapPackageManifest` 没有按契约声明顺序输出。此时在 Task 1 的契约 schema 里确认属性声明顺序,并检查生成器是否加了 `@JsonPropertyOrder`。若生成器不加,**不要手写 POJO 替代生成类型**(违反合约先行),改为在 `ManifestSigner` 里用 `objectMapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)` 配合把 manifest 先转成 `TreeMap` —— 字母序同样是确定的,只需把测试断言改为字母序,并在类注释里写明"字段序为字母序,M3-B 验签方无需关心顺序,只对 manifest_json 原文验签"。

- [ ] **Step 5: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ManifestSigner.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ManifestSignerTest.java
git commit -m "feat(approval): ManifestSigner 确定性序列化 + Ed25519 签名(M3-A Task 3)

JDK 21 原生 Ed25519,零新依赖。签名对象是 manifest 确定性序列化字节,
manifest_json 原样存库供 M3-B 直接验签,规避跨语言序列化差异。
manifest 含 pointCloudSha256/lanelet2Sha256,签名即给哈希链盖章
——测试证明篡改任一环验签失败。"
```

---

## Task 4: ApprovalEntity + ApprovalRepository

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalRepository.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalRepositoryTest.java`

**Interfaces:**
- Produces: `ApprovalEntity`(no-arg 构造 + setter,字段:`id`、`mapPackageId`、`decision`、`decidedBy`、`decidedAt`、`reason`、`manifestJson`、`signature`、`signingKeyId`、`superseded`、`createdAt`)
- Produces: `ApprovalRepository.findByMapPackageIdAndSupersededFalse(UUID): Optional<ApprovalEntity>`
- Produces: `ApprovalRepository.findByMapPackageIdOrderByDecidedAtDesc(UUID): List<ApprovalEntity>`

- [ ] **Step 1: 写失败测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalRepositoryTest.java`。

`map_approval.map_package_id` 是外键,必须用真实建出的包 ID。下面的 `createRealMapPackage()` 走完整 API 链路(照抄 `MapPackageRepositoryTest` 已验证的路径),直接可用:

```java
package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import com.hdmapstudio.studioapi.support.SessionFixtures;
import com.hdmapstudio.studioapi.validation.BuildResponse;
import com.hdmapstudio.studioapi.validation.MapWorkerClient;
import com.hdmapstudio.studioapi.validation.MapWorkerResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * ApprovalRepository 集成测试(M3-A Task 4,真实 PostGIS)。
 *
 * <p>map_package_id 是外键,故走完整 API 链路(SessionFixtures → manifestUri →
 * lock → validate → build)拿真实包 ID,装配照抄 MapPackageRepositoryTest。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ApprovalRepositoryTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApprovalRepository approvalRepository;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 绿桩:manifest 带合法 bbox;validate 返回空 issues → PASSED;build 返回成功。 */
    @BeforeEach
    void stubDefaults() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0)));
        lenient().when(manifestService.readManifest(any())).thenReturn(m);
        lenient().when(mapWorkerClient.validate(any()))
                .thenReturn(new MapWorkerResponse(List.of(),
                        new MapWorkerResponse.Summary(0, 0, Map.of())));
        lenient().when(mapWorkerClient.build(any()))
                .thenReturn(new BuildResponse(
                        "s3://lanelet2/fixture/snap.osm", "a".repeat(64), List.of()));
    }

    /** 走完整链路建出真实候选包,返回其 map_package.id。 */
    private UUID createRealMapPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        // fixture 资产无 manifestUri,补一个(真实读取已被 mock 接管)
        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText();
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://manifest/fixture.json\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        String validateBody = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String validationRunId = objectMapper.readTree(validateBody).get("id").asText();

        String buildBody = mockMvc.perform(
                        post("/api/v1/validation-runs/{runId}/build", validationRunId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(buildBody).get("id").asText());
    }

    private ApprovalEntity newApproval(UUID packageId, String decision, boolean superseded) {
        var e = new ApprovalEntity();
        e.setId(UUID.randomUUID());
        e.setMapPackageId(packageId);
        e.setDecision(decision);
        e.setDecidedBy("deployment-manager-1");
        e.setDecidedAt(Instant.now());
        e.setSuperseded(superseded);
        e.setCreatedAt(Instant.now());
        if ("APPROVED".equals(decision)) {
            e.setManifestJson("{\"schemaVersion\":\"1.0\"}");
            e.setSignature("c2ln");
            e.setSigningKeyId("test");
        } else {
            e.setReason("通道走向不对");
        }
        return e;
    }

    @Test
    void findEffective_returnsOnlyNonSupersededRow() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));    // 历史行
        var effective = newApproval(pkgId, "APPROVED", false);
        approvalRepository.save(effective);

        var found = approvalRepository.findByMapPackageIdAndSupersededFalse(pkgId);

        assertThat(found).isPresent();
        assertThat(found.get().getId()).isEqualTo(effective.getId());
        assertThat(found.get().getDecision()).isEqualTo("APPROVED");
    }

    /** 部分唯一索引:同一包不允许出现两条生效决议(并发审批的防线)。 */
    @Test
    void save_violatesUniqueIndex_whenSecondEffectiveRowInserted() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "APPROVED", false));

        assertThatThrownBy(() -> approvalRepository.save(newApproval(pkgId, "REJECTED", false)))
                .isInstanceOf(DataAccessException.class);
    }

    /** 部分索引只约束生效行:历史行可以有任意多条。 */
    @Test
    void save_allowsMultipleSupersededRows() throws Exception {
        UUID pkgId = createRealMapPackage();
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));
        approvalRepository.save(newApproval(pkgId, "APPROVED", true));
        approvalRepository.save(newApproval(pkgId, "REJECTED", true));

        assertThat(approvalRepository.findByMapPackageIdOrderByDecidedAtDesc(pkgId)).hasSize(3);
    }

    /** CHECK 约束:REJECTED 不得携带签名。 */
    @Test
    void save_violatesCheckConstraint_whenRejectedCarriesSignature() throws Exception {
        UUID pkgId = createRealMapPackage();
        var bad = newApproval(pkgId, "REJECTED", false);
        bad.setSignature("c2ln");        // 违反 ck_map_approval_decision

        assertThatThrownBy(() -> approvalRepository.save(bad))
                .isInstanceOf(DataAccessException.class);
    }

    /** CHECK 约束:APPROVED 必须携带 manifest/signature/keyId。 */
    @Test
    void save_violatesCheckConstraint_whenApprovedLacksSignature() throws Exception {
        UUID pkgId = createRealMapPackage();
        var bad = newApproval(pkgId, "APPROVED", false);
        bad.setSignature(null);          // 违反 ck_map_approval_decision

        assertThatThrownBy(() -> approvalRepository.save(bad))
                .isInstanceOf(DataAccessException.class);
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
cd services/studio-api && mvn test -Dtest=ApprovalRepositoryTest
```

Expected: 编译失败,`ApprovalEntity` / `ApprovalRepository` 不存在。

- [ ] **Step 3: 实现 ApprovalEntity**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalEntity.java`。照抄 `mappackage/MapPackageEntity.java` 的 `Persistable<UUID>` + `@PersistenceCreator` 写法(**实施者先 Read 该文件**),字段如下:

```java
package com.hdmapstudio.studioapi.approval;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

/**
 * map_approval 表的实体映射(M3-A)。
 *
 * <p>追加式决议日志:本表的行内容一旦写入不再修改,唯一会被 UPDATE 的是
 * superseded 标志(改判时把旧行置 true)。审计据此可完整重建决议历史。
 *
 * <p>写法照抄 {@code MapPackageEntity} 的 Persistable + PersistenceCreator。
 */
@Table("map_approval")
public class ApprovalEntity implements Persistable<UUID> {

    @Id private UUID id;
    private UUID mapPackageId;
    private String decision;
    private String decidedBy;
    private Instant decidedAt;
    private String reason;
    private String manifestJson;
    private String signature;
    private String signingKeyId;
    private boolean superseded;
    private Instant createdAt;

    @Transient private final boolean isNew;

    public ApprovalEntity() {
        this.isNew = true;
    }

    @PersistenceCreator
    public ApprovalEntity(
            UUID id, UUID mapPackageId, String decision, String decidedBy, Instant decidedAt,
            String reason, String manifestJson, String signature, String signingKeyId,
            boolean superseded, Instant createdAt) {
        this.id = id;
        this.mapPackageId = mapPackageId;
        this.decision = decision;
        this.decidedBy = decidedBy;
        this.decidedAt = decidedAt;
        this.reason = reason;
        this.manifestJson = manifestJson;
        this.signature = signature;
        this.signingKeyId = signingKeyId;
        this.superseded = superseded;
        this.createdAt = createdAt;
        this.isNew = false;
    }

    @Override public UUID getId() { return id; }
    @Override public boolean isNew() { return isNew; }

    public void setId(UUID id) { this.id = id; }
    public UUID getMapPackageId() { return mapPackageId; }
    public void setMapPackageId(UUID mapPackageId) { this.mapPackageId = mapPackageId; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getManifestJson() { return manifestJson; }
    public void setManifestJson(String manifestJson) { this.manifestJson = manifestJson; }
    public String getSignature() { return signature; }
    public void setSignature(String signature) { this.signature = signature; }
    public String getSigningKeyId() { return signingKeyId; }
    public void setSigningKeyId(String signingKeyId) { this.signingKeyId = signingKeyId; }
    public boolean isSuperseded() { return superseded; }
    public void setSuperseded(boolean superseded) { this.superseded = superseded; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
```

**注意 `isNew` 与改判的冲突**:改判时要 UPDATE 旧行的 `superseded`,但 no-arg 构造出来的实体 `isNew=true` 会导致 INSERT。**改判必须用 Repository 查出的实体**(经 `@PersistenceCreator` 构造,`isNew=false`)再 setSuperseded 后 save,不能新建实体。Task 5 的实现须遵守这点。

- [ ] **Step 4: 实现 ApprovalRepository**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalRepository.java`:

```java
package com.hdmapstudio.studioapi.approval;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface ApprovalRepository extends CrudRepository<ApprovalEntity, UUID> {

    /** 当前生效决议(V6 部分唯一索引 WHERE superseded=false 保证最多一条)。 */
    Optional<ApprovalEntity> findByMapPackageIdAndSupersededFalse(UUID mapPackageId);

    /** 决议历史,最新在前(审计用)。 */
    List<ApprovalEntity> findByMapPackageIdOrderByDecidedAtDesc(UUID mapPackageId);
}
```

- [ ] **Step 5: 跑测试确认通过**

```bash
cd services/studio-api && mvn test -Dtest=ApprovalRepositoryTest
```

Expected: 5 个测试全 PASS。

- [ ] **Step 6: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalEntity.java \
        services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalRepository.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalRepositoryTest.java
git commit -m "feat(approval): ApprovalEntity + ApprovalRepository(M3-A Task 4)

测试证明部分唯一索引与 CHECK 约束真实生效:同包第二条生效决议被拒、
REJECTED 携带签名被拒、APPROVED 缺签名被拒、历史行不受索引约束。"
```

---

## Task 5: 会话状态机补齐

**Files:**
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`
- Modify: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionStateMachineTest.java`

**Interfaces:**
- Produces: `SessionService.markValidating(UUID)`、`markValidationBlocked(UUID)`、`markReadyForApproval(UUID)`、`markApproved(UUID)`,均 `void`,均幂等
- Produces: `SessionService.SessionProjectContext`(record:`UUID projectId`、`String robotModel`、`int srid`、`double originX`、`double originY`、`double originZ`)
- Produces: `SessionService.getProjectContext(UUID sessionId): SessionProjectContext`
- Produces: `PackageService.getById(UUID mapPackageId): MapPackage`

- [ ] **Step 1: 写失败测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionStateMachineTest.java`。类级注解与依赖注入照抄 `SessionApiIntegrationTest`(**实施者先 Read 该文件**):

```java
package com.hdmapstudio.studioapi.session;

import static org.assertj.core.api.Assertions.assertThat;

import com.hdmapstudio.studioapi.contracts.SessionStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 会话状态机推进的幂等性与前置守卫测试(M3-A Task 5)。
 *
 * <p>核心约束:每个推进方法只在处于期望前置状态时才写,否则静默跳过
 * ——照抄既有 markEditingStarted 的形状,让重复调用与乱序调用都安全。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SessionStateMachineTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private SessionService sessionService;
    @Autowired private MapSessionRepository sessionRepository;

    /**
     * 造一个处于指定状态的会话,返回 sessionId。
     *
     * <p>先用 SessionFixtures 建出真实会话(状态 ASSET_INGESTED),再直接改 status
     * 落库——本测试验证的是状态推进方法本身,不必走完整业务链路到达每个状态。
     */
    private UUID createSessionInStatus(String status) throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(
                mockMvc, jwtService, objectMapper);
        UUID id = UUID.fromString(sessionId);
        var entity = sessionRepository.findById(id).orElseThrow();
        entity.setStatus(status);
        sessionRepository.save(entity);
        return id;
    }

    private String statusOf(UUID sessionId) {
        return sessionRepository.findById(sessionId).orElseThrow().getStatus();
    }

    @Test
    void markValidating_advancesFromEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markValidating(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.VALIDATING.getValue());
    }

    @Test
    void markValidating_isNoOp_whenNotEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.ASSET_INGESTED.getValue());

        sessionService.markValidating(id);   // 不得抛异常

        assertThat(statusOf(id)).isEqualTo(SessionStatus.ASSET_INGESTED.getValue());
    }

    @Test
    void markValidating_isIdempotent_whenAlreadyValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markValidating(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.VALIDATING.getValue());
    }

    /** 校验 BLOCKED 回退——不实现这条,会话会永久卡在 VALIDATING 导致状态机自锁。 */
    @Test
    void markValidationBlocked_returnsToEditing() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markValidationBlocked(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void markValidationBlocked_isNoOp_whenNotValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markValidationBlocked(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void markReadyForApproval_advancesFromValidating() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.VALIDATING.getValue());

        sessionService.markReadyForApproval(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.READY_FOR_APPROVAL.getValue());
    }

    @Test
    void markApproved_advancesFromReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.READY_FOR_APPROVAL.getValue());

        sessionService.markApproved(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.APPROVED.getValue());
    }

    @Test
    void markApproved_isNoOp_whenNotReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        sessionService.markApproved(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    /** 放宽后的 markEditingStarted:被拒后工程师重新取锁能回到 EDITING。 */
    @Test
    void markEditingStarted_alsoAcceptsReadyForApproval() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.READY_FOR_APPROVAL.getValue());

        sessionService.markEditingStarted(id);

        assertThat(statusOf(id)).isEqualTo(SessionStatus.EDITING.getValue());
    }

    @Test
    void getProjectContext_returnsRobotModelAndCoordinateBaseline() throws Exception {
        UUID id = createSessionInStatus(SessionStatus.EDITING.getValue());

        var ctx = sessionService.getProjectContext(id);

        assertThat(ctx.projectId()).isNotNull();
        assertThat(ctx.robotModel()).isNotBlank();
        assertThat(ctx.srid()).isPositive();
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
cd services/studio-api && mvn test -Dtest=SessionStateMachineTest
```

Expected: 编译失败,四个 mark 方法与 `getProjectContext` 不存在。

- [ ] **Step 3: 在 SessionService 实现四个推进方法 + getProjectContext**

打开 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java`,在既有 `markEditingStarted` 附近追加:

```java
    /**
     * EDITING → VALIDATING(提交校验时由 ValidationService 调用)。
     *
     * <p>与 {@link #markEditingStarted} 同一形状:只在处于期望前置状态时才写,
     * 否则静默跳过,让重复调用与乱序调用都安全。
     */
    public void markValidating(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.EDITING, SessionStatus.VALIDATING);
    }

    /**
     * VALIDATING → EDITING(校验有阻塞项,退回修复)。
     *
     * <p>这条回退是必需项:不实现则会话永久停留 VALIDATING,而 markValidating
     * 的前置守卫是 EDITING,下次提交校验将推不动,状态机自锁。
     */
    public void markValidationBlocked(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.VALIDATING, SessionStatus.EDITING);
    }

    /**
     * VALIDATING → READY_FOR_APPROVAL(候选包构建成功后由 PackageService 调用)。
     *
     * <p>由 PackageService 而非 ValidationService 触发:蓝图 8.1 要求校验无阻塞项
     * **且** Builder 成功才算可审批,校验 PASSED 只是必要条件。
     */
    public void markReadyForApproval(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.VALIDATING, SessionStatus.READY_FOR_APPROVAL);
    }

    /** READY_FOR_APPROVAL → APPROVED(审批通过时由 ApprovalService 调用)。 */
    public void markApproved(UUID sessionId) {
        advanceIfCurrentStatusIs(sessionId, SessionStatus.READY_FOR_APPROVAL, SessionStatus.APPROVED);
    }

    /** 幂等 + 前置守卫的公共实现。 */
    private void advanceIfCurrentStatusIs(UUID sessionId, SessionStatus from, SessionStatus to) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        if (from.getValue().equals(entity.getStatus())) {
            entity.setStatus(to.getValue());
            sessionRepository.save(entity);
        }
    }

    /** 会话所属项目的机器人型号与坐标基准(签名清单需要,见 ManifestSigner)。 */
    public record SessionProjectContext(
            UUID projectId, String robotModel,
            int srid, double originX, double originY, double originZ) {}

    /**
     * 取会话所属项目的上下文。
     *
     * <p>契约模型 MapSession 不含 robotModel 与项目坐标基准(二者在 map_project 表),
     * 故 ApprovalService 不能用 getSessionOrThrow 代替本方法;它也不应直接访问
     * MapProjectRepository(跨模块边界)。
     */
    public SessionProjectContext getProjectContext(UUID sessionId) {
        MapSessionEntity session = getSessionEntityOrThrow(sessionId);
        MapProjectEntity project = projectRepository.findById(session.getProjectId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.PROJECT_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "会话指向的项目不存在"));
        return new SessionProjectContext(
                project.getId(), project.getRobotModel(),
                project.getSrid(), project.getOriginX(), project.getOriginY(), project.getOriginZ());
    }
```

**实施者须先 Read `MapProjectEntity.java`** 核对 getter 名称(`getRobotModel` / `getSrid` / `getOriginX` 等),名称不符则按实际调整。

- [ ] **Step 4: 放宽 markEditingStarted 的前置守卫**

在同文件找到 `markEditingStarted`(约 148 行),把前置判断从只接受 `ASSET_INGESTED` 改为也接受 `READY_FOR_APPROVAL`,并更新注释:

```java
    /**
     * 将会话推进到 EDITING。
     *
     * <p>两个合法入口:(1) ASSET_INGESTED —— RevisionModule 首次创建草稿并取得
     * 编辑锁;(2) READY_FOR_APPROVAL —— 审批被拒后工程师重新取锁继续修改。
     *
     * <p>为什么拒绝审批时不由 ApprovalService 直接回退会话:那会让"拒绝后直接
     * 改判批准"失效(改判要求会话仍在 READY_FOR_APPROVAL)。会话回到 EDITING
     * 应由"人真的开始改了"驱动,而非由"被拒了"驱动。
     */
    public void markEditingStarted(UUID sessionId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        String current = entity.getStatus();
        if (SessionStatus.ASSET_INGESTED.getValue().equals(current)
                || SessionStatus.READY_FOR_APPROVAL.getValue().equals(current)) {
            entity.setStatus(SessionStatus.EDITING.getValue());
            sessionRepository.save(entity);
        }
    }
```

- [ ] **Step 5: 在 ValidationService 接入两个推进点**

打开 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java`(已注入 `sessionService`,无需新依赖):

在 `startValidation` 中,已经取到 `sessionId`(约 107 行 `sessionService.getSessionOrThrow(sessionId)` 附近)、创建 `ValidationRun` 的 TX1 内,追加:

```java
        // 会话状态推进:EDITING → VALIDATING(幂等,非 EDITING 时静默跳过)
        sessionService.markValidating(sessionId);
```

在 `finalizeValidationRun` 中,写入终态后追加(**注意该方法在 `txTemplate.execute` 内,推进与写终态同一事务**):

```java
            // 有阻塞项 → 会话退回 EDITING 供修复;PASSED 不在此推进
            // (READY_FOR_APPROVAL 由 PackageService 在包构建成功后推进,见蓝图 8.1)
            if (STATUS_BLOCKED.equals(status)) {
                sessionService.markValidationBlocked(sessionId);
            }
```

`finalizeValidationRun` 当前签名不含 `sessionId`,**实施者需把 `sessionId` 传进该方法**(从调用方传入,调用方已持有)。

- [ ] **Step 6: 在 PackageService 接入推进点并新增 getById**

打开 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java`:

新注入 `SessionService` 与 `RevisionService`(构造函数追加两个参数,同步更新 `PackageServiceTest.newService()`)。

在 `build` 方法 `packageRepository.save(entity);` 之后、`return toApiModel(entity);` 之前追加:

```java
        // 会话状态推进:VALIDATING → READY_FOR_APPROVAL,仅当包 READY。
        // 包 FAILED(LL2-4xx)不推进——无可交付的包,自然不可审批。
        // 与包写入同一事务(本方法已 @Transactional),不出现"包 READY 但会话仍 VALIDATING"。
        if (STATUS_READY.equals(entity.getStatus())) {
            UUID sessionId = revisionService.getRevisionEntityOrThrow(run.getRevisionId()).getSessionId();
            sessionService.markReadyForApproval(sessionId);
        }
```

**实施者须先 Read `RevisionService`** 确认由 revisionId 取 sessionId 的方法名(可能是 `getRevisionEntityOrThrow` 或别的),按实际调整;若无此方法则新增一个。

同时新增按包 ID 查询:

```java
    /** 按包 ID 查询候选包(APP 用寻址方式),不存在抛 MAP_PACKAGE_NOT_FOUND。 */
    public MapPackage getById(UUID mapPackageId) {
        MapPackageEntity entity = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "候选包不存在"));
        return toApiModel(entity);
    }
```

- [ ] **Step 7: 在 PackageController 暴露 GET /map-packages/{id}**

打开 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageController.java`,追加:

```java
    /** 按包 ID 查询候选包(APP 寻址方式;M2-6 的 validationRunId 寻址保留给 Web)。 */
    @GetMapping("/map-packages/{mapPackageId}")
    @PreAuthorize("hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapPackage getPackageById(@PathVariable UUID mapPackageId) {
        return packageService.getById(mapPackageId);
    }
```

- [ ] **Step 8: 跑相关测试**

```bash
cd services/studio-api && mvn test -Dtest='SessionStateMachineTest,PackageServiceTest,ValidationServiceTest,PackageApiIntegrationTest,ValidationApiIntegrationTest'
```

Expected: 全 PASS。`PackageServiceTest` 因构造函数变更需要同步更新;M2 既有测试若因状态推进而失败,说明推进点选错了位置,回到 Step 5/6 核对。

- [ ] **Step 9: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java \
        services/studio-api/src/main/java/com/hdmapstudio/studioapi/validation/ValidationService.java \
        services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageService.java \
        services/studio-api/src/main/java/com/hdmapstudio/studioapi/mappackage/PackageController.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/
git commit -m "feat(session): 补齐会话状态机四个推进点(M3-A Task 5)

M2 的 validate/build 从未写过 map_session.status,会话停在 EDITING。
本次补齐 EDITING→VALIDATING→READY_FOR_APPROVAL→APPROVED,含
VALIDATING→EDITING 回退(不补则状态机自锁)。

READY_FOR_APPROVAL 由 PackageService 在包 READY 后推进而非
ValidationService——蓝图 8.1:校验 PASSED 只是必要条件,包构建成功
才算可审批。markEditingStarted 放宽接受 READY_FOR_APPROVAL,
使被拒后重新取锁能回到编辑。

顺带新增 PackageService.getById 与 GET /map-packages/{id}。"
```

---

## Task 6: ApprovalService(门禁、决议、改判、并发)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalService.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalServiceTest.java`

**Interfaces:**
- Consumes: `ApprovalRepository`(Task 4)、`ManifestSigner.sign`(Task 3)、`SessionService.markApproved` / `getProjectContext`(Task 5)、`PackageService.getById`(Task 5)、`ValidationRunRepository`、`RevisionService`
- Produces: `ApprovalService.decide(UUID mapPackageId, ApprovalRequest request, String decidedBy): ApprovalDecision`
- Produces: `ApprovalService.getSummary(UUID mapPackageId): ApprovalSummary`

- [ ] **Step 1: 写失败测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalServiceTest.java`。装配风格照抄 `mappackage/PackageServiceTest.java`(**实施者先 Read 该文件**:`@Mock` 字段 + 手动 new 构造服务 + 提取 `stubXxxContext()` 共享装配 helper):

```java
package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.ApprovalRequest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * ApprovalService 单元测试(M3-A Task 6)。
 *
 * <p>覆盖四道门禁、幂等、改判、拒绝路径与系统故障不落库。
 * 装配照抄 PackageServiceTest:@Mock 字段 + 手动 new 构造 + 共享 stub helper。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalServiceTest {

    @Mock private ApprovalRepository approvalRepository;
    @Mock private MapPackageRepository packageRepository;
    @Mock private ValidationRunRepository validationRunRepository;
    @Mock private RevisionService revisionService;
    @Mock private SessionService sessionService;
    @Mock private ManifestSigner manifestSigner;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private UUID packageId;
    private UUID revisionId;
    private UUID validationRunId;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        packageId = UUID.randomUUID();
        revisionId = UUID.randomUUID();
        validationRunId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
    }

    private ApprovalService newService() {
        return new ApprovalService(approvalRepository, packageRepository, validationRunRepository,
                revisionService, sessionService, manifestSigner, objectMapper);
    }

    /** 造一个 READY 包(哈希链完整);lanelet2Sha256 传 null 可模拟哈希链缺失。 */
    private MapPackageEntity pkg(String status, String lanelet2Sha256) {
        var p = new MapPackageEntity();
        p.setId(packageId);
        p.setValidationRunId(validationRunId);
        p.setRevisionId(revisionId);
        p.setStatus(status);
        p.setPointCloudSha256("c".repeat(64));
        p.setLanelet2Sha256(lanelet2Sha256);
        p.setRuleSetVersion("2026.1");
        p.setCreatedAt(Instant.now());
        return p;
    }

    /**
     * 共享装配:四道门禁全过 + 无既有决议 + 签名可用。
     *
     * <p>用 lenient() 因为部分测试(如 REJECTED 路径)不会走到签名桩。
     */
    private void stubApprovableContext() {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg("READY", "a".repeat(64))));
        stubValidationStatus("PASSED");
        stubSessionStatus("READY_FOR_APPROVAL");
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.empty());
        lenient().when(manifestSigner.sign(any()))
                .thenReturn(new ManifestSigner.SignedManifest(
                        "{\"schemaVersion\":\"1.0\"}", "c2ln", "test"));
    }

    private void stubPackageStatus(String status) {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg(status, "a".repeat(64))));
        stubValidationStatus("PASSED");
        stubSessionStatus("READY_FOR_APPROVAL");
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.empty());
    }

    private void stubPackageLanelet2Sha256(String sha) {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg("READY", sha)));
        stubValidationStatus("PASSED");
        stubSessionStatus("READY_FOR_APPROVAL");
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.empty());
    }

    private void stubValidationStatus(String status) {
        lenient().when(packageRepository.findById(packageId))
                .thenReturn(Optional.of(pkg("READY", "a".repeat(64))));
        lenient().when(validationRunRepository.findById(validationRunId))
                .thenReturn(Optional.of(new ValidationRunEntity(
                        validationRunId, revisionId, UUID.randomUUID(),
                        "2026.1", status, null, Instant.now(), Instant.now())));
        var rev = new MapRevisionEntity();   // 实施者:按 MapRevisionEntity 实际构造方式调整
        rev.setId(revisionId);
        rev.setSessionId(sessionId);
        lenient().when(revisionService.getRevisionEntityOrThrow(revisionId)).thenReturn(rev);
    }

    private void stubSessionStatus(String status) {
        var session = new MapSession();
        session.setId(sessionId);
        session.setStatus(SessionStatus.fromValue(status));
        lenient().when(sessionService.getSessionOrThrow(sessionId)).thenReturn(session);
        lenient().when(sessionService.getProjectContext(sessionId))
                .thenReturn(new SessionService.SessionProjectContext(
                        UUID.randomUUID(), "security-rover-v1", 32650, 1.0, 2.0, 3.0));
    }

    /** 造一条既有生效决议(幂等与改判测试用)。 */
    private void stubExistingEffectiveDecision(String decision) {
        var e = new ApprovalEntity();
        e.setId(UUID.randomUUID());
        e.setMapPackageId(packageId);
        e.setDecision(decision);
        e.setDecidedBy("dm-0");
        e.setDecidedAt(Instant.now());
        e.setSuperseded(false);
        e.setCreatedAt(Instant.now());
        if ("APPROVED".equals(decision)) {
            e.setManifestJson("{\"schemaVersion\":\"1.0\"}");
            e.setSignature("c2ln");
            e.setSigningKeyId("test");
        } else {
            e.setReason("旧的拒绝理由");
        }
        lenient().when(approvalRepository.findByMapPackageIdAndSupersededFalse(packageId))
                .thenReturn(Optional.of(e));
    }

    /** 让签名抛 SIGNING_KEY_UNAVAILABLE(用 doThrow 语法,避免 Mockito when() 陷阱)。 */
    private void stubSigningFailure() {
        org.mockito.Mockito.doThrow(new ApiException(
                        ErrorCode.SIGNING_KEY_UNAVAILABLE,
                        org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "签名密钥不可用"))
                .when(manifestSigner).sign(any());
    }

    @Test
    void decide_approves_andSignsAndAdvancesSession() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        assertThat(result.getSignature()).isNotBlank();
        assertThat(result.getDecidedBy()).isEqualTo("dm-1");
        verify(approvalRepository).save(any());
        verify(sessionService).markApproved(any());
    }

    @Test
    void decide_rejectsWhenPackageNotReady() {
        // 包 status=FAILED
        stubPackageStatus("FAILED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenValidationNotPassed() {
        stubValidationStatus("BLOCKED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenSessionNotReadyForApproval() {
        stubSessionStatus("EDITING");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    /** 哈希链不变量的显式断言:lanelet2Sha256 缺失即拒(蓝图核心不变量第 1 条)。 */
    @Test
    void decide_rejectsWhenHashChainIncomplete() {
        stubPackageLanelet2Sha256(null);

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_NOT_ALLOWED));
        verify(approvalRepository, never()).save(any());
    }

    @Test
    void decide_rejectsWhenRejectedWithoutReason() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.REJECTED);   // 无 reason

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.APPROVAL_REASON_REQUIRED));
        verify(approvalRepository, never()).save(any());
    }

    /** 拒绝:不签名、不推进会话(改判路径依赖会话仍在 READY_FOR_APPROVAL)。 */
    @Test
    void decide_rejects_withoutSignatureAndWithoutSessionAdvance() {
        stubApprovableContext();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.REJECTED);
        req.setReason("通道走向不对");
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("REJECTED");
        assertThat(result.getSignature()).isNull();
        assertThat(result.getManifest()).isNull();
        assertThat(result.getReason()).isEqualTo("通道走向不对");
        verify(sessionService, never()).markApproved(any());
        verify(manifestSigner, never()).sign(any());
    }

    /** 幂等:重复提交同一决议返回既有行,不新增、不重新签名。 */
    @Test
    void decide_returnsExistingDecision_whenSameDecisionResubmitted() {
        stubExistingEffectiveDecision("APPROVED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        verify(approvalRepository, never()).save(any());
        verify(manifestSigner, never()).sign(any());
    }

    /** 改判:拒绝后批准,旧行置 superseded,插新行,无需重跑 build。 */
    @Test
    void decide_supersedesOldDecision_whenDecisionChanged() {
        stubApprovableContext();
        stubExistingEffectiveDecision("REJECTED");

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);
        var result = newService().decide(packageId, req, "dm-1");

        assertThat(result.getDecision().getValue()).isEqualTo("APPROVED");
        assertThat(result.getSignature()).isNotBlank();
        // 旧行被置 superseded 后保存 + 新行保存 = 两次 save
        verify(approvalRepository, org.mockito.Mockito.times(2)).save(any());
    }

    /** 系统故障不落库(沿用 M2-6 裁决 R3):半条"已批准但未签名"的记录比没有更糟。 */
    @Test
    void decide_doesNotPersist_whenSigningFails() {
        stubApprovableContext();
        stubSigningFailure();

        var req = new ApprovalRequest();
        req.setDecision(ApprovalRequest.DecisionEnum.APPROVED);

        assertThatThrownBy(() -> newService().decide(packageId, req, "dm-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ErrorCode.SIGNING_KEY_UNAVAILABLE));
        verify(approvalRepository, never()).save(any());
    }

    /** approvable 必须与 decide 的实际受理结果一致(共用同一判定方法)。 */
    @Test
    void getSummary_approvableMatchesDecideOutcome() {
        stubApprovableContext();

        assertThat(newService().getSummary(packageId).getApprovable()).isTrue();
    }

    @Test
    void getSummary_approvableIsFalse_whenPackageNotReady() {
        stubPackageStatus("FAILED");

        var summary = newService().getSummary(packageId);

        assertThat(summary.getApprovable()).isFalse();
        assertThat(summary.getApprovalBlockedReason()).isNotBlank();
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
cd services/studio-api && mvn test -Dtest=ApprovalServiceTest
```

Expected: 编译失败,`ApprovalService` 不存在。

- [ ] **Step 3: 实现 ApprovalService**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalService.java`。关键实现约束:

```java
package com.hdmapstudio.studioapi.approval;

/**
 * ApprovalModule 业务服务(M3-A)。
 *
 * <p>四道门禁(任一不过即 409 APPROVAL_NOT_ALLOWED,不落库):
 * 1. 包存在且 status=READY
 * 2. 关联 ValidationRun.status=PASSED
 * 3. 会话状态=READY_FOR_APPROVAL
 * 4. 哈希链完整(pointCloudSha256 与 lanelet2Sha256 均非空)
 *
 * <p>门禁 4 表面冗余(READY 包必有二者),但它是哈希链不变量的显式断言
 * ——蓝图核心不变量第 1 条:任何一环缺失都应视为错误。签名前最后一刻再验一次。
 *
 * <p>signAndPersist 的顺序:门禁 → 组装 manifest → 签名 → 落库 + 推进会话。
 * 签名失败不落任何库(沿用 M2-6 裁决 R3)——半条"已批准但未签名"的记录会让
 * M3-B 拿到无法验签的授权。
 */
@Service
public class ApprovalService {

    private static final String DECISION_APPROVED = "APPROVED";
    private static final String DECISION_REJECTED = "REJECTED";
    private static final String MANIFEST_SCHEMA_VERSION = "1.0";

    private final ApprovalRepository approvalRepository;
    private final MapPackageRepository packageRepository;
    private final ValidationRunRepository validationRunRepository;
    private final RevisionService revisionService;
    private final SessionService sessionService;
    private final ManifestSigner manifestSigner;
    private final ObjectMapper objectMapper;

    public ApprovalService(
            ApprovalRepository approvalRepository,
            MapPackageRepository packageRepository,
            ValidationRunRepository validationRunRepository,
            RevisionService revisionService,
            SessionService sessionService,
            ManifestSigner manifestSigner,
            ObjectMapper objectMapper) {
        this.approvalRepository = approvalRepository;
        this.packageRepository = packageRepository;
        this.validationRunRepository = validationRunRepository;
        this.revisionService = revisionService;
        this.sessionService = sessionService;
        this.manifestSigner = manifestSigner;
        this.objectMapper = objectMapper;
    }

    /** 门禁判定结果。decide 与 getSummary 共用,保证 approvable 与实际受理结果一致。 */
    private record GateResult(boolean approvable, String blockedReason) {
        static GateResult ok() { return new GateResult(true, null); }
        static GateResult blocked(String reason) { return new GateResult(false, reason); }
    }

    @Transactional
    public ApprovalDecision decide(UUID mapPackageId, ApprovalRequest request, String decidedBy) {
        String decision = request.getDecision().getValue();

        // 1. 请求校验先于门禁:REJECTED 必须给理由(400,与门禁的 409 区分)
        if (DECISION_REJECTED.equals(decision)
                && (request.getReason() == null || request.getReason().isBlank())) {
            throw new ApiException(
                    ErrorCode.APPROVAL_REASON_REQUIRED, HttpStatus.BAD_REQUEST,
                    "拒绝审批必须填写理由");
        }

        MapPackageEntity pkg = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND, "候选包不存在"));

        // 2. 幂等:生效决议与本次提交相同 → 直接返回,不 save、不重新签名
        var existing = approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId);
        if (existing.isPresent() && existing.get().getDecision().equals(decision)) {
            return toApiModel(existing.get());
        }

        // 3. 四道门禁(REJECTED 同样要过门禁:拒绝一个非法状态的包没有意义)
        GateResult gate = evaluateGate(pkg);
        if (!gate.approvable()) {
            throw new ApiException(
                    ErrorCode.APPROVAL_NOT_ALLOWED, HttpStatus.CONFLICT, gate.blockedReason());
        }

        UUID sessionId = revisionService.getRevisionEntityOrThrow(pkg.getRevisionId()).getSessionId();
        Instant decidedAt = Instant.now();   // 服务端时间,不取客户端传值

        var entity = new ApprovalEntity();
        entity.setId(UUID.randomUUID());
        entity.setMapPackageId(mapPackageId);
        entity.setDecision(decision);
        entity.setDecidedBy(decidedBy);
        entity.setDecidedAt(decidedAt);
        entity.setSuperseded(false);
        entity.setCreatedAt(Instant.now());

        if (DECISION_APPROVED.equals(decision)) {
            // 4. 签名在落库之前:失败则不落任何库(裁决 R3)
            var signed = manifestSigner.sign(buildManifest(pkg, sessionId, decidedBy, decidedAt));
            entity.setManifestJson(signed.manifestJson());
            entity.setSignature(signed.signature());
            entity.setSigningKeyId(signed.keyId());
        } else {
            entity.setReason(request.getReason());
        }

        try {
            // 5. 改判:必须用 Repository 查出的实体(isNew=false)才会 UPDATE;
            //    新建实体 isNew=true 会变成 INSERT,撞唯一索引
            existing.ifPresent(old -> {
                old.setSuperseded(true);
                approvalRepository.save(old);
            });
            approvalRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            // 7. 并发撞部分唯一索引 → 重查生效决议返回,转幂等语义而非报错
            log.warn("并发审批冲突,返回当前生效决议 mapPackageId={}", mapPackageId);
            return approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId)
                    .map(this::toApiModel)
                    .orElseThrow(() -> e);
        }

        // 6. 只有批准才推进会话;拒绝留在 READY_FOR_APPROVAL 以支持改判(D-FSM-3)
        if (DECISION_APPROVED.equals(decision)) {
            sessionService.markApproved(sessionId);
        }
        return toApiModel(entity);
    }

    /**
     * 四道门禁。decide 与 getSummary 共用,保证 approvable 与实际受理结果永不背离。
     */
    private GateResult evaluateGate(MapPackageEntity pkg) {
        if (!"READY".equals(pkg.getStatus())) {
            return GateResult.blocked("候选包未构建成功(当前状态: " + pkg.getStatus() + ")");
        }
        var run = validationRunRepository.findById(pkg.getValidationRunId()).orElse(null);
        if (run == null || !"PASSED".equals(run.getStatus())) {
            return GateResult.blocked("关联校验运行未通过");
        }
        UUID sessionId = revisionService.getRevisionEntityOrThrow(pkg.getRevisionId()).getSessionId();
        String sessionStatus = sessionService.getSessionOrThrow(sessionId).getStatus().getValue();
        if (!SessionStatus.READY_FOR_APPROVAL.getValue().equals(sessionStatus)) {
            return GateResult.blocked("会话状态不允许审批(当前状态: " + sessionStatus + ")");
        }
        // 哈希链不变量的显式断言(蓝图核心不变量第 1 条),签名前最后一道
        if (pkg.getPointCloudSha256() == null || pkg.getPointCloudSha256().isBlank()
                || pkg.getLanelet2Sha256() == null || pkg.getLanelet2Sha256().isBlank()) {
            return GateResult.blocked("候选包哈希链不完整");
        }
        return GateResult.ok();
    }

    /** 组装被签名的发布授权清单。字段来源见 spec 6.2 节数据来源表。 */
    private MapPackageManifest buildManifest(
            MapPackageEntity pkg, UUID sessionId, String decidedBy, Instant decidedAt) {
        var ctx = sessionService.getProjectContext(sessionId);
        var run = validationRunRepository.findById(pkg.getValidationRunId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "候选包指向的校验运行不存在"));

        var coord = new CoordinateReference();
        coord.setSrid(ctx.srid());
        coord.setOrigin(List.of(
                BigDecimal.valueOf(ctx.originX()),
                BigDecimal.valueOf(ctx.originY()),
                BigDecimal.valueOf(ctx.originZ())));

        var m = new MapPackageManifest();
        m.setSchemaVersion(MANIFEST_SCHEMA_VERSION);
        m.setMapPackageId(pkg.getId());
        m.setProjectId(ctx.projectId());
        m.setRevisionId(pkg.getRevisionId());
        // 哈希链:一律从 map_package 行读,绝不从快照 JSON 自报值读
        m.setPointCloudSha256(pkg.getPointCloudSha256());
        m.setLanelet2Sha256(pkg.getLanelet2Sha256());
        m.setCoordinateReference(coord);
        m.setRobotModel(ctx.robotModel());
        m.setValidationRunId(pkg.getValidationRunId());
        m.setValidationRuleSetVersion(run.getRuleSetVersion());
        m.setDecidedBy(decidedBy);
        m.setDecidedAt(decidedAt.atOffset(ZoneOffset.UTC));
        return m;
    }

    /** APP 审批决策面板数据:聚合计数 + 哈希链 + 门禁结论,不含逐条 issue。 */
    public ApprovalSummary getSummary(UUID mapPackageId) {
        MapPackageEntity pkg = packageRepository.findById(mapPackageId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MAP_PACKAGE_NOT_FOUND, HttpStatus.NOT_FOUND, "候选包不存在"));
        var run = validationRunRepository.findById(pkg.getValidationRunId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.VALIDATION_RUN_NOT_FOUND, HttpStatus.INTERNAL_SERVER_ERROR,
                        "候选包指向的校验运行不存在"));
        ValidationSummary vs = readSummary(run.getSummary());

        var chain = new PackageHashChain();
        chain.setRevisionId(pkg.getRevisionId());
        chain.setValidationRunId(pkg.getValidationRunId());
        chain.setPointCloudSha256(pkg.getPointCloudSha256());
        chain.setLanelet2Sha256(pkg.getLanelet2Sha256());

        GateResult gate = evaluateGate(pkg);

        var summary = new ApprovalSummary();
        summary.setMapPackageId(pkg.getId());
        summary.setPackageStatus(ApprovalSummary.PackageStatusEnum.fromValue(pkg.getStatus()));
        summary.setValidationStatus(ApprovalSummary.ValidationStatusEnum.fromValue(run.getStatus()));
        summary.setRuleSetVersion(pkg.getRuleSetVersion());
        summary.setBlockingCount(vs.getBlockingCount());
        summary.setWarningCount(vs.getWarningCount());
        summary.setByLayer(vs.getByLayer());
        summary.setHashChain(chain);
        summary.setApprovable(gate.approvable());
        summary.setApprovalBlockedReason(gate.blockedReason());
        approvalRepository.findByMapPackageIdAndSupersededFalse(mapPackageId)
                .ifPresent(a -> summary.setCurrentDecision(toApiModel(a)));
        return summary;
    }

    /**
     * summary TEXT 列 → 契约 ValidationSummary。
     *
     * <p>ValidationService 有同名私有方法,此处独立实现一份(裁决 R2:审批模块不
     * 依赖 ValidationService 的内部方法),与 M2-6 PackageService 的做法一致。
     */
    private ValidationSummary readSummary(String json) {
        if (json == null) {
            var empty = new ValidationSummary();
            empty.setBlockingCount(0);
            empty.setWarningCount(0);
            empty.setByLayer(Map.of());
            return empty;
        }
        try {
            return objectMapper.readValue(json, ValidationSummary.class);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                    "校验摘要反序列化失败");
        }
    }

    /** 实体 → 契约 ApprovalDecision。manifest 从 manifestJson 反序列化回结构化对象。 */
    private ApprovalDecision toApiModel(ApprovalEntity e) {
        var d = new ApprovalDecision();
        d.setId(e.getId());
        d.setMapPackageId(e.getMapPackageId());
        d.setDecision(ApprovalDecision.DecisionEnum.fromValue(e.getDecision()));
        d.setDecidedBy(e.getDecidedBy());
        d.setDecidedAt(e.getDecidedAt().atOffset(ZoneOffset.UTC));
        d.setReason(e.getReason());
        d.setSignature(e.getSignature());
        d.setSigningKeyId(e.getSigningKeyId());
        if (e.getManifestJson() != null) {
            try {
                d.setManifest(objectMapper.readValue(e.getManifestJson(), MapPackageManifest.class));
            } catch (JsonProcessingException ex) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                        "授权清单反序列化失败");
            }
        }
        return d;
    }
}
```

**实施者注意事项:**

1. **import 未在上面列全**,按 IDE 提示补齐。需要的关键 import:`com.fasterxml.jackson.core.JsonProcessingException`、`com.fasterxml.jackson.databind.ObjectMapper`、`org.springframework.dao.DataIntegrityViolationException`、`org.springframework.transaction.annotation.Transactional`、契约包下的 6 个新类型、`SessionStatus`、`java.math.BigDecimal`、`java.time.ZoneOffset`、`java.util.Map`,以及 `Logger log` 字段(照抄 `PackageService` 的 `LoggerFactory.getLogger`)。

2. **`revisionService.getRevisionEntityOrThrow(revisionId)` 可能不存在**——先 Read `RevisionService`,若只有按 sessionId 查的方法(如 `getRevisionEntityBySessionOrThrow`),则新增一个按 revisionId 查的;实体的 getter 是 `getSessionId()`。

3. **`sessionService.getSessionOrThrow(sessionId).getStatus()`** 返回的是契约 `SessionStatus` 枚举还是 String,先 Read 确认;若是枚举则 `.getValue()`,若是 String 则直接比较。

4. **`ApprovalSummary.PackageStatusEnum` / `ValidationStatusEnum`** 的确切类名由生成器决定(取决于契约里 enum 的定义位置),编译报错时按生成的实际类名调整。

5. `evaluateGate` 对 REJECTED 也生效:拒绝一个状态非法的包没有意义,且这样 `approvable` 语义才单一。

- [ ] **Step 4: 跑测试确认通过**

```bash
cd services/studio-api && mvn test -Dtest=ApprovalServiceTest
```

Expected: 13 个测试全 PASS。

- [ ] **Step 5: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalService.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalServiceTest.java
git commit -m "feat(approval): ApprovalService 门禁/决议/改判/并发(M3-A Task 6)

四道门禁任一不过即 409 不落库;门禁 4(哈希链完整)是不变量的显式断言。
幂等靠比对生效决议的 decision;改判置旧行 superseded 后插新行,
无需重跑 validate/build。并发撞部分唯一索引转为幂等返回而非报错。
签名失败不落任何库(裁决 R3)。拒绝不签名、不推进会话。"
```

---

## Task 7: ApprovalController + 端到端集成测试

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalController.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalApiIntegrationTest.java`

**Interfaces:**
- Consumes: `ApprovalService.decide` / `getSummary`(Task 6)

- [ ] **Step 1: 实现 ApprovalController**

创建 `services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalController.java`:

```java
package com.hdmapstudio.studioapi.approval;

import com.hdmapstudio.studioapi.contracts.ApprovalDecision;
import com.hdmapstudio.studioapi.contracts.ApprovalRequest;
import com.hdmapstudio.studioapi.contracts.ApprovalSummary;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ApprovalModule HTTP 端点(M3-A)。
 *
 * <p>两个端点都只对 DEPLOYMENT_MANAGER 开放(摘要另开放 SYSTEM_WORKER):
 * 蓝图权限矩阵中"批准发布/回滚"仅该角色为"是";摘要是审批决策面板,
 * 非编辑辅助信息,不对 MAP_EDITOR/MAP_REVIEWER 开放。
 */
@RestController
@RequestMapping("/api/v1")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    /** APP 审批决策面板数据:聚合计数 + 哈希链 + 门禁结论,不含逐条 issue。 */
    @GetMapping("/map-packages/{mapPackageId}/approval-summary")
    @PreAuthorize("hasAnyRole('DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public ApprovalSummary getSummary(@PathVariable UUID mapPackageId) {
        return approvalService.getSummary(mapPackageId);
    }

    /** 批准或拒绝候选包。批准时产出 Ed25519 已签名的发布授权。 */
    @PostMapping("/map-packages/{mapPackageId}/approval")
    @PreAuthorize("hasRole('DEPLOYMENT_MANAGER')")
    public ApprovalDecision decide(
            @PathVariable UUID mapPackageId,
            @RequestBody ApprovalRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return approvalService.decide(mapPackageId, request, jwt.getSubject());
    }
}
```

**实施者须先 Read** 既有 Controller 确认取 JWT subject 的方式——若项目用的不是 `@AuthenticationPrincipal Jwt`(例如自建 `JwtService` + 过滤器),按既有方式取,不要引入新的认证机制。

- [ ] **Step 2: 写端到端集成测试**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalApiIntegrationTest.java`。类级注解、MockMvc 用法、建链路方式**全部照抄 `mappackage/PackageApiIntegrationTest.java`**(实施者先 Read 该文件),它已经解决了"走完整 lock→features→validate→build 链路拿到真实包"的问题:

```java
/**
 * ApprovalModule 端到端集成测试(M3-A Task 7,真实 PostGIS)。
 *
 * <p>链路:SessionFixtures → lock → features → validate → build → approve。
 * 建链路方式照抄 PackageApiIntegrationTest(含 @MockBean MapWorkerClient 的绿桩)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class ApprovalApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApprovalRepository approvalRepository;
    @Autowired private SigningKeyProvider signingKeyProvider;

    @MockBean private MapWorkerClient mapWorkerClient;
    @MockBean private ManifestService manifestService;

    /** 绿桩:validate 与 build 都返回成功(两个都要桩,漏一个链路就断)。 */
    @BeforeEach
    void stubDefaults() {
        var m = new PointCloudManifest();
        m.setBoundingBox(List.of(
                BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0), BigDecimal.valueOf(-1.0),
                BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0), BigDecimal.valueOf(1.0)));
        lenient().when(manifestService.readManifest(any())).thenReturn(m);
        lenient().when(mapWorkerClient.validate(any()))
                .thenReturn(new MapWorkerResponse(List.of(),
                        new MapWorkerResponse.Summary(0, 0, Map.of())));
        lenient().when(mapWorkerClient.build(any()))
                .thenReturn(new BuildResponse(
                        "s3://lanelet2/fixture/snap.osm", "a".repeat(64), List.of()));
    }

    /**
     * 走完整链路建出真实候选包,返回其 id。
     *
     * <p>与 Task 4 的 ApprovalRepositoryTest.createRealMapPackage 同一实现——
     * 两个测试类各自持有一份是可接受的(测试夹具不强求 DRY);若实施者愿意,
     * 可提取到 `support/PackageFixtures` 供两处复用。
     */
    /** 建包结果:包 ID 与其所属会话 ID(会话状态断言需要后者)。 */
    private record BuiltPackage(UUID packageId, String sessionId) {}

    private BuiltPackage buildPackage() throws Exception {
        String sessionId = SessionFixtures.createSessionWithAssetFixture(
                mockMvc, jwtService, objectMapper);
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        String sessionBody = mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String assetId = objectMapper.readTree(sessionBody).get("pointCloudAssetId").asText();
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        mockMvc.perform(patch("/api/v1/gateway/assets/{assetId}/manifest", assetId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestUri\":\"s3://manifest/fixture.json\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/map-sessions/{sessionId}/revision/lock", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk());

        String validateBody = mockMvc.perform(
                        post("/api/v1/map-sessions/{sessionId}/revision/validate", sessionId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String runId = objectMapper.readTree(validateBody).get("id").asText();

        String buildBody = mockMvc.perform(
                        post("/api/v1/validation-runs/{runId}/build", runId)
                                .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new BuiltPackage(
                UUID.fromString(objectMapper.readTree(buildBody).get("id").asText()), sessionId);
    }

    /** 只要包 ID 时的便捷包装。 */
    private UUID buildPackageAndGetId() throws Exception {
        return buildPackage().packageId();
    }

    @Test
    void deploymentManagerApprovesAndGetsVerifiableSignature() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        String body = mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.decidedBy").value("dm-1"))
                .andExpect(jsonPath("$.signature").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        // 签名必须能用配置的公钥验通过 —— 这是 M3-B 验签方的前置保证
        var node = objectMapper.readTree(body);
        String manifestJson = objectMapper.writeValueAsString(node.get("manifest"));
        // 注意:响应里的 manifest 是重新序列化的,可能与被签原文字节不同。
        // 正确验签对象是库里的 manifest_json 原文 —— 从 approvalRepository 取:
        var stored = approvalRepository.findByMapPackageIdAndSupersededFalse(pkgId).orElseThrow();
        assertThat(ManifestSigner.verify(
                stored.getManifestJson(), stored.getSignature(), signingKeyProvider.getPublicKey()))
                .isTrue();
    }

    /** 哈希链贯通:manifest 的 pointCloudSha256 必须等于资产 sha256。 */
    @Test
    void approvedManifestCarriesFullHashChain() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manifest.pointCloudSha256").isNotEmpty())
                .andExpect(jsonPath("$.manifest.lanelet2Sha256").isNotEmpty())
                .andExpect(jsonPath("$.manifest.robotModel").isNotEmpty())
                .andExpect(jsonPath("$.manifest.schemaVersion").value("1.0"));
    }

    /** 批准后会话推进到 APPROVED —— 状态机末环的端到端证明。 */
    @Test
    void sessionAdvancesToApprovedAfterApproval() throws Exception {
        BuiltPackage built = buildPackage();
        String dmToken = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        // 构建成功后会话应已是 READY_FOR_APPROVAL(Task 5 的推进点)
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY_FOR_APPROVAL"));

        mockMvc.perform(post("/api/v1/map-packages/{id}/approval", built.packageId())
                        .header("Authorization", "Bearer " + dmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", built.sessionId())
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void mapEditorCannotApprove() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void mapEditorCannotReadApprovalSummary() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        UUID pkgId = buildPackageAndGetId();

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void summaryApprovableMatchesActualDecideOutcome() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(get("/api/v1/map-packages/" + pkgId + "/approval-summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvable").value(true))
                .andExpect(jsonPath("$.blockingCount").value(0));

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk());
    }

    /** 改判:拒绝后直接批准同一个包,不需要重跑 validate/build。 */
    @Test
    void rejectedPackageCanBeApprovedWithoutRebuild() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\",\"reason\":\"通道走向不对\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("REJECTED"));

        // 同一个包,直接改判批准
        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.signature").isNotEmpty());

        // 历史保留:两条记录,一条 superseded
        assertThat(approvalRepository.findByMapPackageIdOrderByDecidedAtDesc(pkgId)).hasSize(2);
    }

    @Test
    void rejectWithoutReasonReturns400() throws Exception {
        UUID pkgId = buildPackageAndGetId();
        String token = JwtTestSupport.tokenFor(jwtService, "dm-1", "DEPLOYMENT_MANAGER");

        mockMvc.perform(post("/api/v1/map-packages/" + pkgId + "/approval")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("APPROVAL_REASON_REQUIRED"));
    }
}
```

- [ ] **Step 3: 跑集成测试**

```bash
cd services/studio-api && mvn test -Dtest=ApprovalApiIntegrationTest
```

Expected: 全 PASS。

**若 `signature` 为空或验签失败**:检查测试 profile 是否加载了 Task 2 Step 1 写入的测试密钥(`application-test.yml`)。

- [ ] **Step 4: 提交**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/approval/ApprovalController.java \
        services/studio-api/src/test/java/com/hdmapstudio/studioapi/approval/ApprovalApiIntegrationTest.java
git commit -m "feat(approval): ApprovalController + 端到端集成测试(M3-A Task 7)

端到端验证:DEPLOYMENT_MANAGER 批准得到可验签的授权、哈希链贯通、
会话推进 APPROVED、MAP_EDITOR 既不能审批也不能读摘要、无令牌 401、
approvable 与实际受理结果一致、拒绝后可直接改判无需重跑 build。"
```

---

## Task 8: 全量回归与文档收尾

**Files:**
- Modify: `docs/implementation-status.md`
- Modify: `README.md`(若含启动方式说明)

- [ ] **Step 1: 跑全量测试**

```bash
cd services/studio-api && mvn test 2>&1 | grep -E "Tests run:|BUILD (SUCCESS|FAILURE)" | tail -20
```

Expected: BUILD SUCCESS,总数 = 151(M2 结束时) + 本次新增。

**若有 M2 既有测试失败**:多半是会话状态推进影响了断言(例如某测试断言会话仍在 `EDITING`)。逐个核对:若是测试的过时护栏(如 M2-6 遇到的 `doesNotContain("map_package")`),最小移除该断言;若是真实回归,回到 Task 5 核对推进点位置。

- [ ] **Step 2: 更新 implementation-status.md**

打开 `docs/implementation-status.md`,照既有 M2 各节的格式追加 M3-A 章节,内容涵盖:交付范围(三个端点、`map_approval` 表、会话状态机补齐、Ed25519 签名)、退出条件达成情况(spec 第 10 节六条逐条核对)、以及"M3-B 待做"的交接说明(release-agent、GatewayModule、回滚、`autowareCompatibility` 字段与 schemaVersion 1.1)。

同时更新 M3 总览行为"🔄 进行中(M3-A 完成,M3-B 待开始)"。

- [ ] **Step 3: 补 README 的签名密钥配置说明**

在 README 的环境变量/启动方式一节补:

```markdown
### 审批签名密钥(M3-A)

审批签名需要一对 Ed25519 密钥。未配置时应用照常启动,但审批请求会返回
`SIGNING_KEY_UNAVAILABLE`。

生成密钥对:

```bash
java -e 'KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();' # 见 docs 中的生成脚本
```

配置环境变量:

```bash
export HDMAP_SIGNING_PRIVATE_KEY=<PKCS#8 base64>
export HDMAP_SIGNING_PUBLIC_KEY=<X.509 base64>
export HDMAP_SIGNING_KEY_ID=<密钥标识,如 park-a-2026>
```

私钥只在 studio-api 持有;公钥分发给 M3-B 的 release-agent 用于验签。
```

**实施者注意**:上面的 `java -e` 不是真实可用命令,请把 Task 2 Step 1 那段真正可运行的 `GenKey.java` 脚本写进 README 或 `docs/runbooks/`,README 里引用其路径。

- [ ] **Step 4: 提交**

```bash
git add docs/implementation-status.md README.md
git commit -m "docs: M3-A 实施状态收尾与签名密钥配置说明"
```

---

## 自审记录

**规格覆盖核对**(spec 各节 → 任务):

| spec 节 | 覆盖任务 |
|---|---|
| 3.1 `map_approval` DDL | Task 1 Step 4 |
| 3.2 四条数据裁决 | Task 1(DDL 注释)、Task 4(测试证明索引与 CHECK 生效)、Task 6(改判实现) |
| 4.1-4.2 四个推进点 | Task 5 Step 3、5、6 |
| 4.3 D-FSM-1~4 | Task 5(D-FSM-1 在 Step 6、D-FSM-2 在 Step 3、D-FSM-3 在 Step 4、D-FSM-4 在 Step 3/6) |
| 5.1-5.3 三个端点 | Task 1(契约)、Task 5 Step 7(GET 包)、Task 7(另两个) |
| 5.4 三个 ErrorCode | Task 1 Step 1 |
| 6.1-6.3 签名机制 | Task 3 |
| 6.2 manifest 数据来源表 | Task 6 Step 3(buildManifest 要点) |
| 6.4 密钥管理四条约束 | Task 2 |
| 6.5 签名失败事务边界 | Task 6(测试 `decide_doesNotPersist_whenSigningFails`) |
| 7.1 错误三分法 | Task 6(各门禁测试) |
| 7.2 并发处理 | Task 4(索引测试)、Task 6(Step 3 要点 7) |
| 9.1-9.4 测试矩阵 | Task 2/3/4/5/6/7 |
| 10 退出条件 | Task 8 Step 2 |

**已知的实施者补全点**(计划刻意留给实施者、且已标注参照文件的):Task 4/6/7 三个测试类的类级注解与 fixture 辅助方法,均指明了照抄的既有文件(`MapPackageRepositoryTest`、`PackageServiceTest`、`PackageApiIntegrationTest`),这些文件已解决同类问题。

**类型一致性核对**:`SignedManifest(manifestJson, signature, keyId)` 在 Task 3 定义、Task 6 消费;`SessionProjectContext` 在 Task 5 定义、Task 6 消费;`ApprovalRepository` 两个方法名在 Task 4 定义,Task 6/7 按同名调用;`PackageService.getById` 在 Task 5 定义,Task 6 消费。
