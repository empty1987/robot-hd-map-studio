package com.hdmapstudio.releaseagent.gateway;

import java.util.Map;
import java.util.UUID;

/**
 * 机器人网关加载适配器(M3-B Task 9)。
 *
 * <p>release-agent 安装候选包后,调机器人端加载。真实 ROS 1 / Autoware 加载协议未定义
 * (蓝图:遇到未定义协议建适配器 + TODO,不猜测协议),MVP 用 {@link FakeGatewayAdapter} 占位。
 *
 * <p>TODO M3-B+:接入真实 ROS 1 / Autoware 加载协议(mTLS 或签名校验)。
 */
public interface RobotGatewayAdapter {

    /** 触发机器人加载候选包。 */
    LoadResult load(UUID deploymentJobId);

    /** 加载结果。 */
    record LoadResult(Result result, Map<String, Object> payload) {
        public static LoadResult ok() {
            return new LoadResult(Result.OK, Map.of());
        }

        public static LoadResult failed(String reason) {
            return new LoadResult(Result.LOAD_FAILED, Map.of("reason", reason));
        }

        public static LoadResult timeout() {
            return new LoadResult(Result.TIMEOUT, Map.of("reason", "gateway_timeout"));
        }
    }

    /** 加载结果枚举(对齐 contracts DeploymentResult)。 */
    enum Result { OK, LOAD_FAILED, TIMEOUT }
}
