package com.hdmapstudio.releaseagent.gateway;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 假机器人网关适配器(M3-B Task 9)。
 *
 * <p>真实 ROS 1 / Autoware 加载协议未定义时的占位实现。按配置
 * {@code hdmap.gateway.fake.result}(默认 OK)返回固定结果,供 Compose 端到端演示。
 *
 * <p>TODO M3-B+:替换为真实 RobotGatewayAdapter 实现(接入 ROS 1 / Autoware 加载协议)。
 */
@Component
@ConditionalOnProperty(name = "hdmap.gateway.adapter", havingValue = "fake", matchIfMissing = true)
public class FakeGatewayAdapter implements RobotGatewayAdapter {

    private static final Logger log = LoggerFactory.getLogger(FakeGatewayAdapter.class);

    private final Result result;

    public FakeGatewayAdapter(@Value("${hdmap.gateway.fake.result:OK}") String result) {
        this.result = Result.valueOf(result.trim().toUpperCase());
    }

    @Override
    public LoadResult load(UUID deploymentJobId) {
        log.info("FakeGateway load deploymentJobId={} → {}", deploymentJobId, result);
        return switch (result) {
            case OK -> LoadResult.ok();
            case LOAD_FAILED -> LoadResult.failed("fake_load_failed");
            case TIMEOUT -> LoadResult.timeout();
        };
    }
}
