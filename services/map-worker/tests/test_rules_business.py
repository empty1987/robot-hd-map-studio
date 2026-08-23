"""BIZ-3xx 业务安全规则测试(规格第 176-188 行)。"""
from app.features import ParsedFeature
from app.validation.rules_business import run_business_rules
from app.validation.result import Severity

BBOX_CENTER = (0.0, 0.0, 0.0)


def _channel(fid, coords, speed=10.0, **props):
    p = {"direction": "FORWARD", "widthMeters": 1.0, "speedLimitKph": speed, "enabled": True}
    p.update(props)
    return ParsedFeature(fid, "CHANNEL", "LineString", coords, p)


def _dock(fid, coord, anchor=False):
    return ParsedFeature(fid, "DOCK", "Point", [coord],
                         {"dockType": "PARKING", "headingDeg": 0, "clearanceMeters": 1.0,
                          "isLocalizationAnchor": anchor})


def _zone(fid, ring, zone_type="NO_GO_ZONE"):
    return ParsedFeature(fid, "ZONE", "Polygon", [ring],
                         {"zoneType": zone_type, "enabled": True, "speedLimitKph": None})


def test_biz_301_no_anchor_reported():
    docks = [_dock("d1", [0, 0, 0], anchor=False)]
    issues = run_business_rules(docks, BBOX_CENTER)
    biz301 = [i for i in issues if i.code == "BIZ-301"]
    assert len(biz301) == 1
    assert biz301[0].anchor == BBOX_CENTER  # 跨对象,锚点=包围盒中心
    assert biz301[0].feature_id is None


def test_biz_301_has_anchor_no_issue():
    docks = [_dock("d1", [0, 0, 0], anchor=True)]
    assert not any(i.code == "BIZ-301" for i in run_business_rules(docks, BBOX_CENTER))


def test_biz_302_multiple_anchors_reported():
    docks = [_dock("d1", [0, 0, 0], anchor=True), _dock("d2", [10, 10, 0], anchor=True)]
    issues = run_business_rules(docks, BBOX_CENTER)
    biz302 = [i for i in issues if i.code == "BIZ-302"]
    assert len(biz302) >= 1
    assert all(i.severity == Severity.BLOCKING for i in biz302)


def test_biz_302_single_anchor_no_issue():
    docks = [_dock("d1", [0, 0, 0], anchor=True)]
    assert not any(i.code == "BIZ-302" for i in run_business_rules(docks, BBOX_CENTER))


def test_biz_303_valid_speed_no_issue():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=10.0)
    assert not any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_303_speed_over_limit_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=25.0)  # > 18
    issues = run_business_rules([ch], BBOX_CENTER)
    biz303 = [i for i in issues if i.code == "BIZ-303"]
    assert len(biz303) == 1
    assert biz303[0].feature_id == "c1"


def test_biz_303_speed_zero_or_negative_reported():
    ch = _channel("c1", [[0, 0, 0], [10, 0, 0]], speed=0.0)  # 0 < v 不满足
    assert any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_303_speed_missing_reported():
    ch = ParsedFeature("c1", "CHANNEL", "LineString", [[0, 0, 0], [10, 0, 0]],
                       {"direction": "FORWARD", "widthMeters": 1.0, "enabled": True})  # 无 speedLimitKph
    assert any(i.code == "BIZ-303" for i in run_business_rules([ch], BBOX_CENTER))


def test_biz_304_channel_crosses_no_go_zone_reported():
    ch = _channel("c1", [[0, -5, 0], [0, 5, 0]])  # 穿过禁行区
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]])
    issues = run_business_rules([ch, zone], BBOX_CENTER)
    biz304 = [i for i in issues if i.code == "BIZ-304"]
    assert len(biz304) == 1
    assert biz304[0].feature_id == "c1"


def test_biz_304_channel_outside_no_go_zone_no_issue():
    ch = _channel("c1", [[10, 10, 0], [20, 10, 0]])  # 在禁行区外
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]])
    assert not any(i.code == "BIZ-304" for i in run_business_rules([ch, zone], BBOX_CENTER))


def test_biz_304_non_no_go_zone_not_checked():
    # SPEED_ZONE 不参与通道相交判定
    ch = _channel("c1", [[0, -5, 0], [0, 5, 0]])
    zone = _zone("z1", [[-2, -2, 0], [2, -2, 0], [2, 2, 0], [-2, 2, 0], [-2, -2, 0]],
                 zone_type="SPEED_ZONE")
    assert not any(i.code == "BIZ-304" for i in run_business_rules([ch, zone], BBOX_CENTER))
