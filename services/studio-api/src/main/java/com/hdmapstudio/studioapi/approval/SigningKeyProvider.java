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
