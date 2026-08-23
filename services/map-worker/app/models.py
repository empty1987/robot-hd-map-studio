"""map-worker 内部契约的 pydantic 模型(见计划"内部契约"节)。

不进 packages/contracts openapi 生成(约束 11),Java 侧 MapWorkerResponse 各自实现。

JSON 键统一 camelCase(与内部契约文档、Java DTO 一致):Python 字段保持 snake_case
(Pythonic),用 alias_generator=to_camel 让序列化/反序列化的 JSON 键是 camelCase
(snapshotId / pointCloudMeta / boundingBox / minX / blockingCount / byLayer)。
populate_by_name=True 允许构造时用字段名(测试代码用字段名构造)。
"""
from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class CamelModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class BoundingBox(CamelModel):
    min_x: float
    min_y: float
    min_z: float
    max_x: float
    max_y: float
    max_z: float


class Origin(CamelModel):
    x: float
    y: float
    z: float


class PointCloudMeta(CamelModel):
    srid: int
    origin: Origin
    sha256: str
    bounding_box: BoundingBox


class ValidateRequest(CamelModel):
    snapshot_id: str
    snapshot_content: str
    point_cloud_meta: PointCloudMeta


class IssueAnchor(CamelModel):
    x: float
    y: float
    z: float


class ValidationIssueModel(CamelModel):
    code: str
    severity: str  # BLOCKING | WARNING
    message: str
    feature_id: str | None = None
    anchor: IssueAnchor


class ValidationSummaryModel(CamelModel):
    blocking_count: int
    warning_count: int
    by_layer: dict[str, int]


class ValidateResponse(CamelModel):
    issues: list[ValidationIssueModel]
    summary: ValidationSummaryModel
