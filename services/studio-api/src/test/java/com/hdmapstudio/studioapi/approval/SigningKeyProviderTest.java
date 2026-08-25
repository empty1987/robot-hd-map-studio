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
