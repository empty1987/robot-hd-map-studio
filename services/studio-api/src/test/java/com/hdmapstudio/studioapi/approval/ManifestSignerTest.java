package com.hdmapstudio.studioapi.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateReference;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapPackageManifest;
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

    // 对齐 Spring Boot 生产 ObjectMapper 的日期序列化配置:
    // Spring Boot 默认 WRITE_DATES_AS_TIMESTAMPS=false(ISO-8601 字符串)。
    // 裸 new ObjectMapper() 默认 true(数值时间戳),会与生产格式漂移。
    // 虽然设计上 manifest 原文存库+原文验签(不重建序列化)已规避跨环境漂移,
    // 但测试 ObjectMapper 仍需对齐生产配置,否则测试不代表生产行为。
    private final ObjectMapper objectMapper = new ObjectMapper()
            .findAndRegisterModules()                        // 发现 JavaTimeModule
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);  // 对齐 Spring Boot 默认

    private MapPackageManifest sampleManifest() {
        var coord = new CoordinateReference();
        coord.setSrid(32650);
        coord.setOrigin(List.of(1.0, 2.0, 3.0));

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
