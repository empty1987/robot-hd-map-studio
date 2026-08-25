package com.hdmapstudio.releaseagent.deploy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.contracts.DeploymentResult;
import com.hdmapstudio.studioapi.contracts.DeploymentTriggerRequest;
import com.hdmapstudio.releaseagent.gateway.RobotGatewayAdapter;
import com.hdmapstudio.releaseagent.gateway.RobotGatewayAdapter.LoadResult;
import com.hdmapstudio.releaseagent.install.PackageInstaller;
import com.hdmapstudio.releaseagent.storage.PackageStorage;
import com.hdmapstudio.releaseagent.verify.ManifestVerifier;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * DeployService 编排单元测试(M3-B Task 9 Step 7)。
 *
 * <p>mock 验签/存储/安装/网关/回传,聚焦编排逻辑:
 * 验签→哈希校验→安装→网关→(失败)回滚→回传 的分支覆盖。
 */
@ExtendWith(MockitoExtension.class)
class DeployServiceTest {

    @Mock private ManifestVerifier verifier;
    @Mock private PackageStorage storage;
    @Mock private PackageInstaller installer;
    @Mock private RobotGatewayAdapter gateway;
    @Mock private ReceiptReporter reporter;

    private DeployService deployService;

    @BeforeEach
    void setUp() {
        deployService = new DeployService(
                verifier, storage, installer, gateway, reporter, new ObjectMapper());
    }

    @Test
    @DisplayName("成功:验签+哈希通过,网关 OK → 回传 SUCCESS,不回滚")
    void deploy_succeedsAndReportsSuccess() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID pkgId = UUID.randomUUID();
        byte[] osmBytes = "<osm/>".getBytes(UTF_8);
        DeploymentTriggerRequest req = triggerRequest(jobId, pkgId, osmBytes);

        when(verifier.verify(any(), any())).thenReturn(true);
        when(storage.fetch(any())).thenReturn(osmBytes);
        when(gateway.load(any())).thenReturn(LoadResult.ok());

        deployService.deploy(req);

        verify(installer).install(eq(pkgId), eq(osmBytes));
        verify(reporter).report(eq(jobId), eq(DeploymentResult.SUCCESS), any());
        verify(installer, never()).rollback(any());
    }

    @Test
    @DisplayName("验签失败:拒绝安装,回传 LOAD_FAILED,不拉取/不安装")
    void deploy_rejectsWhenSignatureInvalid() throws Exception {
        UUID jobId = UUID.randomUUID();
        DeploymentTriggerRequest req = triggerRequest(jobId, UUID.randomUUID(), "x".getBytes(UTF_8));
        when(verifier.verify(any(), any())).thenReturn(false);

        deployService.deploy(req);

        verify(reporter).report(eq(jobId), eq(DeploymentResult.LOAD_FAILED), any());
        verify(storage, never()).fetch(any());
        verify(installer, never()).install(any(), any());
    }

    @Test
    @DisplayName("哈希不匹配:拒绝安装,回传 LOAD_FAILED,不安装")
    void deploy_rejectsWhenShaMismatch() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID pkgId = UUID.randomUUID();
        byte[] osmBytes = "<osm/>".getBytes(UTF_8);
        // manifest 声明一个错误的 sha
        DeploymentTriggerRequest req = triggerRequestWithSha(jobId, pkgId, "deadbeef");
        when(verifier.verify(any(), any())).thenReturn(true);
        when(storage.fetch(any())).thenReturn(osmBytes);

        deployService.deploy(req);

        verify(reporter).report(eq(jobId), eq(DeploymentResult.LOAD_FAILED), any());
        verify(installer, never()).install(any(), any());
    }

    @Test
    @DisplayName("网关 LOAD_FAILED:已安装则回滚,回传 LOAD_FAILED")
    void deploy_rollsBackOnLoadFailure() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID pkgId = UUID.randomUUID();
        UUID previous = UUID.randomUUID();
        byte[] osmBytes = "<osm/>".getBytes(UTF_8);
        DeploymentTriggerRequest req = triggerRequest(jobId, pkgId, osmBytes, previous);

        when(verifier.verify(any(), any())).thenReturn(true);
        when(storage.fetch(any())).thenReturn(osmBytes);
        when(gateway.load(any())).thenReturn(LoadResult.failed("load_failed"));

        deployService.deploy(req);

        verify(installer).install(eq(pkgId), eq(osmBytes));
        verify(installer).rollback(eq(previous));
        verify(reporter).report(eq(jobId), eq(DeploymentResult.LOAD_FAILED), any());
    }

    @Test
    @DisplayName("网关 TIMEOUT:回滚,回传 TIMEOUT")
    void deploy_rollsBackOnTimeout() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID pkgId = UUID.randomUUID();
        byte[] osmBytes = "<osm/>".getBytes(UTF_8);
        DeploymentTriggerRequest req = triggerRequest(jobId, pkgId, osmBytes, UUID.randomUUID());

        when(verifier.verify(any(), any())).thenReturn(true);
        when(storage.fetch(any())).thenReturn(osmBytes);
        when(gateway.load(any())).thenReturn(LoadResult.timeout());

        deployService.deploy(req);

        verify(installer).rollback(any());
        verify(reporter).report(eq(jobId), eq(DeploymentResult.TIMEOUT), any());
    }

    /** 构造触发请求,manifest 的 lanelet2Sha256 等于 osmBytes 的真实 SHA256(哈希校验通过)。 */
    private DeploymentTriggerRequest triggerRequest(UUID jobId, UUID pkgId, byte[] osmBytes) throws Exception {
        return triggerRequestWithSha(jobId, pkgId, sha256Hex(osmBytes));
    }

    /** 同上,带 previousStablePackageId(回滚源)。 */
    private DeploymentTriggerRequest triggerRequest(UUID jobId, UUID pkgId, byte[] osmBytes, UUID previous) throws Exception {
        DeploymentTriggerRequest req = triggerRequest(jobId, pkgId, osmBytes);
        req.setPreviousStablePackageId(previous);
        return req;
    }

    /** 构造触发请求,manifest 的 lanelet2Sha256 用指定值(哈希校验可控)。 */
    private DeploymentTriggerRequest triggerRequestWithSha(UUID jobId, UUID pkgId, String sha) {
        String manifest = "{\"lanelet2Sha256\":\"" + sha + "\",\"schemaVersion\":\"1.1\"}";
        return new DeploymentTriggerRequest(
                jobId, pkgId, "osm-key", manifest, "sig-base64", "key-1");
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(bytes));
    }
}
