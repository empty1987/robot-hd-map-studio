package com.hdmapstudio.releaseagent.deploy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.DeploymentResult;
import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;
import com.hdmapstudio.releaseagent.gateway.RobotGatewayAdapter;
import com.hdmapstudio.releaseagent.gateway.RobotGatewayAdapter.LoadResult;
import com.hdmapstudio.releaseagent.gateway.RobotGatewayAdapter.Result;
import com.hdmapstudio.releaseagent.install.PackageInstaller;
import com.hdmapstudio.releaseagent.storage.PackageStorage;
import com.hdmapstudio.releaseagent.verify.ManifestVerifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 发布编排主服务(M3-B Task 9)。
 *
 * <p>无状态执行链:验签 → 拉取 osm 哈希校验 → 原子安装 → 调网关 → 失败回滚 → 回传回执。
 * 任一环节失败均回传 LOAD_FAILED(验签/哈希失败不安装;网关失败已安装则回滚)。
 *
 * <p>哈希校验用 {@link JsonNode} 从 manifestJson 读取 lanelet2Sha256(不反序列化为 POJO):
 * 验签用的是 manifestJson 原文 UTF-8 字节,与签名端一致;哈希校验只需字段值,JsonNode 读取
 * 规避 openapi-generator POJO 反序列化兼容风险。
 */
@Service
public class DeployService {

    private static final Logger log = LoggerFactory.getLogger(DeployService.class);

    private final ManifestVerifier verifier;
    private final PackageStorage storage;
    private final PackageInstaller installer;
    private final RobotGatewayAdapter gateway;
    private final ReceiptReporter reporter;
    private final ObjectMapper objectMapper;

    public DeployService(
            ManifestVerifier verifier,
            PackageStorage storage,
            PackageInstaller installer,
            RobotGatewayAdapter gateway,
            ReceiptReporter reporter,
            ObjectMapper objectMapper) {
        this.verifier = verifier;
        this.storage = storage;
        this.installer = installer;
        this.gateway = gateway;
        this.reporter = reporter;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行发布编排。
     *
     * <p>fire-and-forget:studio-api 侧 ReleaseAgentClient 不等结果(202 即返回),
     * 本方法的成败通过 {@link ReceiptReporter} 异步回传,工单侧超时兜底。
     */
    public void deploy(DeploymentTriggerRequest req) {
        UUID jobId = req.getDeploymentJobId();
        try {
            // 1. 验签(签名是发布的硬门禁,失败不安装)
            if (!verifier.verify(req.getManifestJson(), req.getSignature())) {
                log.warn("验签失败,拒绝安装 jobId={}", jobId);
                reporter.report(jobId, DeploymentResult.LOAD_FAILED,
                        java.util.Map.of("reason", "signature_verification_failed"));
                return;
            }

            // 2. 拉取 osm 文件 + 哈希校验
            byte[] osmBytes = storage.fetch(req.getOsmObjectKey());
            String expectedSha = readLanelet2Sha256(req.getManifestJson());
            String actualSha = sha256Hex(osmBytes);
            if (!expectedSha.equalsIgnoreCase(actualSha)) {
                log.warn("osm 哈希不匹配 jobId={} expected={} actual={}", jobId, expectedSha, actualSha);
                reporter.report(jobId, DeploymentResult.LOAD_FAILED,
                        java.util.Map.of("reason", "osm_sha256_mismatch",
                                "expected", expectedSha, "actual", actualSha));
                return;
            }

            // 3. 原子安装
            installer.install(req.getMapPackageId(), osmBytes);

            // 4. 调机器人网关
            LoadResult loadResult = gateway.load(jobId);

            // 5. 网关结果处理:OK → 回传 SUCCESS;失败 → 回滚 + 回传失败结果
            if (loadResult.result() == Result.OK) {
                reporter.report(jobId, DeploymentResult.SUCCESS, loadResult.payload());
                log.info("发布成功 jobId={}", jobId);
            } else {
                installer.rollback(req.getPreviousStablePackageId());
                reporter.report(jobId, toDeploymentResult(loadResult.result()), loadResult.payload());
                log.warn("网关加载失败,已回滚 jobId={} result={}", jobId, loadResult.result());
            }
        } catch (Exception e) {
            // 拉取失败 / 解析失败 / 安装异常 → 一律 LOAD_FAILED(若已安装则不回滚,留给运维)
            log.error("发布编排异常 jobId={}", jobId, e);
            reporter.report(jobId, DeploymentResult.LOAD_FAILED,
                    java.util.Map.of("reason", "deploy_error:" + e.getMessage()));
        }
    }

    /** 从 manifestJson 读 lanelet2Sha256(用 JsonNode,不依赖 POJO 反序列化)。 */
    private String readLanelet2Sha256(String manifestJson) throws Exception {
        JsonNode node = objectMapper.readTree(manifestJson);
        JsonNode sha = node.get("lanelet2Sha256");
        if (sha == null || sha.asText().isBlank()) {
            throw new IllegalStateException("manifest 缺少 lanelet2Sha256");
        }
        return sha.asText();
    }

    /** 计算字节的 SHA256 十六进制(小写)。 */
    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(bytes));
    }

    /** 本地网关 Result → contracts DeploymentResult 映射。 */
    private static DeploymentResult toDeploymentResult(Result r) {
        return switch (r) {
            case OK -> DeploymentResult.SUCCESS;
            case LOAD_FAILED -> DeploymentResult.LOAD_FAILED;
            case TIMEOUT -> DeploymentResult.TIMEOUT;
        };
    }
}
