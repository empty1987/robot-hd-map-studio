"""规则结果数据类:Issue / Severity / ValidationSummary。"""
from dataclasses import dataclass, field
from enum import Enum


class Severity(str, Enum):
    BLOCKING = "BLOCKING"
    WARNING = "WARNING"


@dataclass(frozen=True)
class Issue:
    code: str
    severity: Severity
    message: str
    anchor: tuple[float, float, float]  # (x, y, z)
    feature_id: str | None = None  # 跨对象问题省略


@dataclass
class ValidationSummary:
    blocking_count: int = 0
    warning_count: int = 0
    by_layer: dict[str, int] = field(default_factory=lambda: {"INPUT": 0, "GEO": 0, "TOPO": 0, "BIZ": 0})

    @staticmethod
    def from_issues(issues: list[Issue]) -> "ValidationSummary":
        s = ValidationSummary()
        for i in issues:
            if i.severity == Severity.BLOCKING:
                s.blocking_count += 1
            else:
                s.warning_count += 1
            layer = i.code.split("-")[0]  # GEO-101 → GEO
            if layer in s.by_layer:
                s.by_layer[layer] += 1
        return s
