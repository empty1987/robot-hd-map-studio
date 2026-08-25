package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/validate 响应(见计划"内部契约"节)。 */
public record MapWorkerResponse(List<Issue> issues, Summary summary) {

    public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {
        // featureId 必须是合法 UUID 字符串(worker 取自快照 feature id,前端 crypto.randomUUID 生成);
        // 非 UUID 会被 Jackson 解析拒绝 → RestClientException → MapWorkerCallException → 终态 FAILED(有意兜底)。
    }
    public record Anchor(double x, double y, double z) {}
    public record Summary(int blockingCount, int warningCount, java.util.Map<String, Integer> byLayer) {}

    /** 是否存在任意 BLOCKING(决定终态 BLOCKED 还是 PASSED)。 */
    public boolean hasBlocking() {
        return issues != null && issues.stream().anyMatch(i -> "BLOCKING".equals(i.severity()));
    }
}
