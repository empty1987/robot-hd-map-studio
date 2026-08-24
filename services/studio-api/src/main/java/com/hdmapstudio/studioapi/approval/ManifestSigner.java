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
