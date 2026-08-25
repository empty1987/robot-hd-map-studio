package com.hdmapstudio.releaseagent.verify;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 发布授权清单验签(M3-B Task 9)。
 *
 * <p>搬 studio-api {@code ManifestSigner.verify} 逻辑:直接对 manifestJson 的 UTF-8 字节
 * 验签,不重新序列化——规避跨服务序列化漂移,与签名端(studio-api ManifestSigner.sign
 * 对 writeValueAsBytes 的字节)完全一致。
 *
 * <p>release-agent 只持有公钥(hdmap.signing.public-key,X.509 base64),无私钥。
 * 公钥未配置时验签总返回 false 并告警——签名是发布的硬门禁,不可绕过。
 */
@Component
public class ManifestVerifier {

    private static final Logger log = LoggerFactory.getLogger(ManifestVerifier.class);
    private static final String ALGORITHM = "Ed25519";

    private final PublicKey publicKey;

    public ManifestVerifier(@Value("${hdmap.signing.public-key:}") String publicKeyBase64) {
        this.publicKey = loadPublicKey(publicKeyBase64);
    }

    /**
     * 验签。
     *
     * @param manifestJson    被签名的 manifest 原文(UTF-8),即 map_approval.manifest_json
     * @param signatureBase64 base64 编码的 Ed25519 签名(原始 64 字节)
     * @return true 通过;false 失败(含公钥未配置 / 签名格式错误 / 验签不匹配)
     */
    public boolean verify(String manifestJson, String signatureBase64) {
        if (publicKey == null) {
            log.warn("验签公钥未配置,拒绝发布(设置 HDMAP_SIGNING_PUBLIC_KEY 启用)");
            return false;
        }
        try {
            Signature v = Signature.getInstance(ALGORITHM);
            v.initVerify(publicKey);
            v.update(manifestJson.getBytes(StandardCharsets.UTF_8));
            return v.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            // 验签失败与异常一律视为不通过(与 ManifestSigner.verify 同语义)
            log.warn("清单验签异常", e);
            return false;
        }
    }

    private PublicKey loadPublicKey(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        try {
            var kf = java.security.KeyFactory.getInstance(ALGORITHM);
            return kf.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            log.error("公钥加载失败,验签不可用", e);
            return null;
        }
    }
}
