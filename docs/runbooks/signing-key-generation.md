# 审批签名密钥生成(M3-A)

M3-A 审批闭环要求一对 Ed25519 密钥:私钥在 `studio-api` 持有用于签名,公钥分发给 M3-B 的 `release-agent` 用于验签。未配置时应用照常启动(仅 WARN 日志),但审批请求返回 `SIGNING_KEY_UNAVAILABLE`。

## 生成密钥对

`studio-api` 读取的是 PKCS#8 私钥与 X.509 公钥的 base64 编码。用单文件 `GenKey.java` 生成(JDK 21 自带 Ed25519,无需额外依赖):

```bash
# 一次性生成 Ed25519 密钥对(输出 PKCS#8 私钥 + X.509 公钥,均为 base64)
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

输出形如:

```
private=MIG2AgEAMBAGByqGSM49AgEGBSuBBAAiBIGeMIGbAgEBBDC...
public=MCowBQYDK2VwAyEA8J9Z3pZ5...
```

## 配置

把输出的两行 base64 分别填入环境变量:

```bash
export HDMAP_SIGNING_PRIVATE_KEY=<PKCS#8 base64,即 private= 后的值>
export HDMAP_SIGNING_PUBLIC_KEY=<X.509 base64,即 public= 后的值>
export HDMAP_SIGNING_KEY_ID=<密钥标识,如 park-a-2026>
```

对应 Spring 配置项(`application.yml` 也可用):

| 环境变量 | Spring 配置项 | 说明 |
|---|---|---|
| `HDMAP_SIGNING_PRIVATE_KEY` | `hdmap.signing.private-key` | PKCS#8 base64,仅 `studio-api` 持有 |
| `HDMAP_SIGNING_PUBLIC_KEY` | `hdmap.signing.public-key` | X.509 base64,分发给 `release-agent` 验签 |
| `HDMAP_SIGNING_KEY_ID` | `hdmap.signing.key-id` | 密钥标识,默认 `dev`,写入 `map_approval.signing_key_id` |

## 安全约束

- 私钥只在 `studio-api` 持有,不分发给任何其他服务或前端。
- 公钥分发给 M3-B 的 `release-agent`,用于对 `map_approval` 生效行的 `signature` 验签后安装。
- 轮换密钥时重新生成密钥对、更新 `keyId`,新审批用新密钥签名;旧 `map_approval` 行仍可凭旧公钥验签(需 `release-agent` 保留历史公钥集合,M3-B 设计)。
- 日志不得输出完整私钥内容(`SigningKeyProvider` 仅在加载失败时记录 WARN,不含密钥字节)。
