package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/build 响应(map-worker M2-5 交付)。 */
public record BuildResponse(String osmObjectKey, String lanelet2Sha256, List<Issue> issues) {

    public record Issue(String code, String severity, String message, UUID featureId, Anchor anchor) {}
    public record Anchor(double x, double y, double z) {}

    /** 是否存在构建失败问题(LL2-4xx 恒为 BLOCKING,非空即失败,决定 MapPackage.status 是 READY 还是 FAILED)。 */
    public boolean hasIssues() {
        return issues != null && !issues.isEmpty();
    }
}
