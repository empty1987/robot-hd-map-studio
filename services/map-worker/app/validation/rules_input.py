"""INPUT-0xx 输入一致性规则(全部 BLOCKING,规格第 144-149 行)。

跨对象问题(无 featureId),锚点取点云包围盒中心。
"""
from app.validation.result import Issue, Severity


def run_input_rules(source: dict, bbox_center: tuple[float, float, float]) -> list[Issue]:
    """INPUT-001: pointCloudSha256 存在且非空;INPUT-002: srid + origin 存在且非空。"""
    issues: list[Issue] = []
    cx, cy, cz = bbox_center

    sha = source.get("pointCloudSha256")
    if not sha:
        issues.append(Issue(
            code="INPUT-001", severity=Severity.BLOCKING,
            message="草稿绑定的点云资源 sha256 缺失", anchor=(cx, cy, cz)))

    srid = source.get("srid")
    origin = source.get("origin")
    if not srid or not origin:
        issues.append(Issue(
            code="INPUT-002", severity=Severity.BLOCKING,
            message="坐标基准(srid/origin)缺失", anchor=(cx, cy, cz)))

    return issues
