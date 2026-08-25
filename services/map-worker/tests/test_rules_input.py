"""INPUT-0xx 规则测试。"""
from app.validation.rules_input import run_input_rules
from app.validation.result import Severity


def _source(sha256="abc123", origin=None, srid=4547):
    return {
        "pointCloudAssetId": "22222222-2222-2222-2222-222222222222",
        "pointCloudSha256": sha256,
        "srid": srid,
        "origin": origin or {"x": 0.0, "y": 0.0, "z": 0.0},
    }


def test_input_001_passes_when_sha256_present():
    # source 段含 sha256 与 assetId,应通过(无 issue)
    issues = run_input_rules(_source(), bbox_center=(5.0, 5.0, 1.0))
    assert issues == []


def test_input_001_fails_when_sha256_missing():
    src = _source()
    src["pointCloudSha256"] = ""
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-001" and i.severity == Severity.BLOCKING for i in issues)
    # 跨对象问题:feature_id 为 None
    assert all(i.feature_id is None for i in issues)
    # 锚点为包围盒中心
    issue = next(i for i in issues if i.code == "INPUT-001")
    assert issue.anchor == (5.0, 5.0, 1.0)


def test_input_002_fails_when_origin_missing():
    src = _source()
    src["origin"] = None
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-002" and i.severity == Severity.BLOCKING for i in issues)


def test_input_002_fails_when_srid_missing():
    src = _source()
    src["srid"] = None
    issues = run_input_rules(src, bbox_center=(5.0, 5.0, 1.0))
    assert any(i.code == "INPUT-002" for i in issues)
