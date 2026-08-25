package com.hdmapstudio.releaseagent.verify;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ManifestVerifier 单元测试(M3-B Task 9 Step 7)。
 *
 * <p>生成 Ed25519 密钥对:私钥签名(模拟 studio-api ManifestSigner),公钥注入验签器。
 */
class ManifestVerifierTest {

    private static final String MANIFEST = "{\"schemaVersion\":\"1.1\",\"lanelet2Sha256\":\"abc\"}";

    @Test
    @DisplayName("验签通过:正确签名")
    void verify_passesForValidSignature() throws Exception {
        KeyPair kp = generateKeyPair();
        ManifestVerifier verifier = new ManifestVerifier(pubBase64(kp));
        String signature = sign(kp, MANIFEST);

        assertThat(verifier.verify(MANIFEST, signature)).isTrue();
    }

    @Test
    @DisplayName("验签失败:manifest 被篡改")
    void verify_failsForTamperedManifest() throws Exception {
        KeyPair kp = generateKeyPair();
        ManifestVerifier verifier = new ManifestVerifier(pubBase64(kp));
        String signature = sign(kp, MANIFEST);

        assertThat(verifier.verify(MANIFEST + "x", signature)).isFalse();
    }

    @Test
    @DisplayName("验签失败:公钥未配置")
    void verify_failsWhenPublicKeyMissing() {
        ManifestVerifier verifier = new ManifestVerifier("");

        assertThat(verifier.verify(MANIFEST, "fake-sig")).isFalse();
    }

    @Test
    @DisplayName("验签失败:签名格式错误")
    void verify_failsForMalformedSignature() throws Exception {
        KeyPair kp = generateKeyPair();
        ManifestVerifier verifier = new ManifestVerifier(pubBase64(kp));

        assertThat(verifier.verify(MANIFEST, "not-base64-signature!!")).isFalse();
    }

    private KeyPair generateKeyPair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private String pubBase64(KeyPair kp) {
        return Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());
    }

    private String sign(KeyPair kp, String manifestJson) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(kp.getPrivate());
        s.update(manifestJson.getBytes(UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }
}
