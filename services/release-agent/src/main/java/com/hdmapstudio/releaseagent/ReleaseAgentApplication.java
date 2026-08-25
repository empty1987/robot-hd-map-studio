package com.hdmapstudio.releaseagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 边缘发布代理(M3-B Task 9)。
 *
 * <p>独立 Spring Boot 服务,与 studio-api 分进程/分容器运行(蓝图:release-agent 必须与
 * studio-api 分进程)。职责:验签 → 拉取 osm 哈希校验 → 原子安装 → 调机器人网关 →
 * 失败回滚 → 回传回执。无状态执行器,所有持久状态在 studio-api 侧。
 *
 * <p>真实 ROS 1 / Autoware 加载协议未定义,用 FakeGatewayAdapter 占位(蓝图:遇到未定义
 * 协议建适配器 + TODO,不猜测协议)。
 */
@SpringBootApplication
public class ReleaseAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(ReleaseAgentApplication.class, args);
    }
}
