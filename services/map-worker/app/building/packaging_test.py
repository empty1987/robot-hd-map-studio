"""packaging 单测:sha256 确定性 + MinIO 上传(集成,需 compose MinIO)。"""
import hashlib, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from app.building.packaging import compute_sha256, upload_osm, build_minio_client


def test_compute_sha256_与stdlib一致():
    xml = "<osm><node id='1' lat='0' lon='0'/></osm>"
    assert compute_sha256(xml) == hashlib.sha256(xml.encode("utf-8")).hexdigest()
    assert len(compute_sha256(xml)) == 64


def test_upload_osm返回s3uri(monkeypatch):
    # 用 fake client 避免依赖真实 MinIO(单元层)
    class FakeClient:
        def __init__(self): self.put = []
        def put_object(self, bucket, key, data, length, content_type):
            self.put.append((bucket, key, length, content_type))
    fake = FakeClient()
    monkeypatch.setattr("app.building.packaging.build_minio_client", lambda: fake)
    uri = upload_osm("<osm/>", "snap-1", "run-1", client=fake)
    assert uri == "s3://lanelet2/run-1/snap-1.osm"
    assert fake.put[0][0] == "lanelet2"
    assert fake.put[0][1] == "run-1/snap-1.osm"
