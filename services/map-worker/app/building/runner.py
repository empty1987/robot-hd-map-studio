"""构建编排:解析 → 缝合 → 生成 .osm → 回读验证 → (失败返回 issues) → 上传 + sha256。

失败(issues 非空)时不上传、不返回 osm_object_key/sha256,只返回 issues。

point_cloud_meta:MVP 占位,未读 origin(固定基准 0,0,见 stitching._make_node
用 PLACEHOLDER_ORIGIN_LAT/LON 反算)。保留参数为签名稳定性,后续里程碑启用。
"""
from app.building.osm_writer import write_osm
from app.building.packaging import compute_sha256, upload_osm
from app.building.stitching import stitch_channels
from app.building.verifier import verify_osm
from app.features import parse_features
from app.models import PointCloudMeta


def run_build(snapshot_content: str, point_cloud_meta: PointCloudMeta,
              validation_run_id: str, snapshot_id: str) -> dict:
    """返回 {osm_object_key, lanelet2_sha256, issues}。issues 非空=失败不产出。

    Args:
        snapshot_content: 快照 JSON 字符串(features.py 的 parse_features 接收 str)。
        point_cloud_meta: 点云元数据(MVP 未读 origin,固定基准 0,0;占位参数)。
        validation_run_id: 校验运行 id,用于上传 object_key 路径。
        snapshot_id: 快照 id,用于上传 object_key 路径。

    Returns:
        dict 键为 snake_case(供 BuildResponse(**result) 构造):
        osm_object_key / lanelet2_sha256 / issues(list[ValidationIssueModel])。
    """
    features = parse_features(snapshot_content)
    stitch_result = stitch_channels(features)
    osm_xml = write_osm(stitch_result)
    issues = verify_osm(stitch_result, osm_xml)
    if issues:
        # LL2-4xx 失败:不上传、不算 sha256,只回传 issues
        return {"osm_object_key": None, "lanelet2_sha256": None, "issues": issues}
    sha256 = compute_sha256(osm_xml)
    # upload_osm 签名:(osm_xml, snapshot_id, validation_run_id, client=None)
    osm_object_key = upload_osm(osm_xml, snapshot_id, validation_run_id)
    return {"osm_object_key": osm_object_key, "lanelet2_sha256": sha256, "issues": []}
