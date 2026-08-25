"""sha256 + MinIO 上传(spec 裁决 R4)。

map-worker 负责上传 .osm 到 MinIO + 算 sha256,回传 osm_object_key/
lanelet2_sha256,studio-api(M2-6)只持久化。
"""
import hashlib
import io

from minio import Minio

from app.config import (MINIO_ENDPOINT, MINIO_ACCESS_KEY, MINIO_SECRET_KEY,
                        MINIO_LANELET2_BUCKET)


def compute_sha256(osm_xml: str) -> str:
    """sha256(UTF-8 字节) → 64 位小写十六进制(与 studio-api SnapshotSerializer 同口径)。"""
    return hashlib.sha256(osm_xml.encode("utf-8")).hexdigest()


def build_minio_client() -> Minio:
    """构造 MinIO 客户端(单元测试可 monkeypatch 替换为 fake)。"""
    return Minio(MINIO_ENDPOINT, access_key=MINIO_ACCESS_KEY,
                 secret_key=MINIO_SECRET_KEY, secure=False)


def upload_osm(osm_xml: str, snapshot_id: str, validation_run_id: str,
               client: Minio | None = None) -> str:
    """上传 .osm 到 MinIO,返回 s3://{bucket}/{runId}/{snapId}.osm。"""
    if client is None:
        client = build_minio_client()
    object_key = f"{validation_run_id}/{snapshot_id}.osm"
    data = osm_xml.encode("utf-8")
    client.put_object(MINIO_LANELET2_BUCKET, object_key, io.BytesIO(data),
                      length=len(data), content_type="application/xml")
    return f"s3://{MINIO_LANELET2_BUCKET}/{object_key}"
