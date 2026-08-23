import type { PointCloudManifest, PotreeAssetLocation } from "../index.js";

// 断言:PotreeAssetLocation 是三个短时预签名 URL 字段,不是 chunk 列表。
const location: PotreeAssetLocation = {
  metadataUri: "https://minio.local/bucket/manifests/asset-1/potree/metadata.json?X-Amz-Signature=abc",
  octreeUri: "https://minio.local/bucket/manifests/asset-1/potree/octree.bin?X-Amz-Signature=abc",
  hierarchyUri: "https://minio.local/bucket/manifests/asset-1/potree/hierarchy.bin?X-Amz-Signature=abc",
};

// 断言:PointCloudManifest 携带 boundingBox(六元组)供前端初始取景,不依赖八叉树加载完成。
const manifest: PointCloudManifest = {
  pointCloudAssetId: "11111111-1111-1111-1111-111111111111",
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  boundingBox: [0, 0, 0, 100, 100, 10],
  pointCount: 1024,
  potree: location,
  trajectory: [],
};

void manifest;
