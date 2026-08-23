package com.hdmapstudio.studioapi.validation;

import java.util.List;
import java.util.UUID;

/** 内部契约 POST /internal/validate 请求(见计划"内部契约"节,不进 openapi 生成)。 */
public record MapWorkerRequest(
        UUID snapshotId,
        String snapshotContent,
        PointCloudMeta pointCloudMeta) {

    public record PointCloudMeta(int srid, Origin origin, String sha256, BoundingBox boundingBox) {}
    public record Origin(double x, double y, double z) {}
    public record BoundingBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}
}
