package com.hdmapstudio.studioapi.deployment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 发布工单超时兜底调度器(M3-B Task 7)。
 *
 * <p>周期扫描 DEPLOYING 且超时(默认 60s)未收到回执的工单,判 FAILED(TIMEOUT)。
 * spec 7.3:不反查 release-agent(它可能崩溃),倾向安全回滚。
 *
 * <p>扫描间隔默认 30s,可由 {@code hdmap.deployment.timeout-scan-ms} 配置。
 * 与服务端 {@code DEPLOYMENT_TIMEOUT_SECONDS}(DeploymentService 内,60s)配合。
 */
@Component
public class DeploymentScheduler {

    private static final Logger log = LoggerFactory.getLogger(DeploymentScheduler.class);

    private final DeploymentService deploymentService;

    public DeploymentScheduler(DeploymentService deploymentService) {
        this.deploymentService = deploymentService;
    }

    /** 周期扫描超时工单。fixedDelay:上次完成后间隔,避免重叠执行。 */
    @Scheduled(fixedDelayString = "${hdmap.deployment.timeout-scan-ms:30000}")
    public void scanTimeouts() {
        try {
            deploymentService.scanTimeouts();
        } catch (Exception e) {
            // 调度异常不传播(避免调度器被禁用),记录告警,下次扫描继续
            log.warn("发布超时扫描异常,下次继续", e);
        }
    }
}
