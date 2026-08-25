"""规则编排入口:解析快照 → 跑 INPUT/GEO → 聚合 → 返回契约响应。

M2-2 只接 INPUT/GEO。M2-3 在此追加 TOPO/BIZ。
worker 无状态、不连库(约束 9):所有判定输入来自 snapshot_content + point_cloud_meta。
"""
from app.features import parse_source, parse_features
from app.models import (
    PointCloudMeta, ValidateResponse, ValidationIssueModel, IssueAnchor,
    ValidationSummaryModel,
)
from app.validation.rules_input import run_input_rules
from app.validation.rules_geometry import run_geometry_rules
from app.validation.rules_topology import run_topology_rules
from app.validation.rules_business import run_business_rules
from app.validation.result import ValidationSummary, Issue


def _bbox_center(meta: PointCloudMeta) -> tuple[float, float, float]:
    bb = meta.bounding_box
    return ((bb.min_x + bb.max_x) / 2, (bb.min_y + bb.max_y) / 2, (bb.min_z + bb.max_z) / 2)


def _to_model(issue: Issue) -> ValidationIssueModel:
    return ValidationIssueModel(
        code=issue.code,
        severity=issue.severity.value,
        message=issue.message,
        feature_id=issue.feature_id,
        anchor=IssueAnchor(x=issue.anchor[0], y=issue.anchor[1], z=issue.anchor[2]),
    )


def run_validation(snapshot_content: str, point_cloud_meta: PointCloudMeta) -> ValidateResponse:
    source = parse_source(snapshot_content)
    features = parse_features(snapshot_content)
    bb = point_cloud_meta.bounding_box
    # geometry.is_within_bbox 按 minX/maxX 键读;pydantic 字段是 min_x,这里映射一次
    bbox = {
        "minX": bb.min_x, "minY": bb.min_y, "minZ": bb.min_z,
        "maxX": bb.max_x, "maxY": bb.max_y, "maxZ": bb.max_z,
    }

    issues: list[Issue] = []
    issues += run_input_rules(source, _bbox_center(point_cloud_meta))
    issues += run_geometry_rules(features, bbox)
    issues += run_topology_rules(features)                          # M2-3 新增:TOPO-2xx
    issues += run_business_rules(features, _bbox_center(point_cloud_meta))  # M2-3 新增:BIZ-3xx

    s = ValidationSummary.from_issues(issues)
    return ValidateResponse(
        issues=[_to_model(i) for i in issues],
        summary=ValidationSummaryModel(
            blocking_count=s.blocking_count, warning_count=s.warning_count,
            by_layer=dict(s.by_layer),
        ),
    )
