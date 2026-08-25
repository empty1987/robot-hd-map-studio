package com.hdmapstudio.studioapi.validation;

import java.util.UUID;

/**
 * 内部契约 POST /internal/build 请求(map-worker M2-5 交付)。
 *
 * <p>内部 record 独立定义,不复用 {@link MapWorkerRequest} 的同名类型——两组
 * record 结构相同但语义上属于不同契约(validate vs build),跨引用会让本类
 * 隐式依赖 MapWorkerRequest 的存在,未来任一方新增字段会互相干扰(设计规格裁决 R6)。
 */
public record BuildRequest(
        UUID snapshotId,
        String snapshotContent,
        PointCloudMeta pointCloudMeta,
        UUID validationRunId) {

    public record PointCloudMeta(int srid, Origin origin, String sha256, BoundingBox boundingBox) {}
    public record Origin(double x, double y, double z) {}
    public record BoundingBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}
}
