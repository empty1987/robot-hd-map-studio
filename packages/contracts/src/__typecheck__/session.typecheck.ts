import type { MapSession, PointCloudManifest, ApiError, Role } from "../index.js";

// 断言 1:MapSession 必须包含状态机与资产绑定字段。
const sampleSession: MapSession = {
  id: "11111111-1111-1111-1111-111111111111",
  projectId: "22222222-2222-2222-2222-222222222222",
  pointCloudAssetId: null,
  status: "ASSET_INGESTED",
  createdBy: null,
  createdAt: "2026-08-06T00:00:00Z",
};

// 断言 2:PointCloudManifest 必须携带坐标基准与轨迹,防止前端在渲染前拿不到坐标系。
const sampleManifest: PointCloudManifest = {
  pointCloudAssetId: sampleSession.id,
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  boundingBox: [0, 0, 0, 100, 100, 10],
  pointCount: 1024,
  potree: {
    metadataUri: "https://example.com/metadata.json",
    octreeUri: "https://example.com/octree.bin",
    hierarchyUri: "https://example.com/hierarchy.bin",
  },
  trajectory: [],
};

// 断言 3:角色枚举必须覆盖蓝图 7.1 的五种角色,拼写错误在这里会编译失败。
const roles: Role[] = [
  "MAP_EDITOR",
  "MAP_REVIEWER",
  "DEPLOYMENT_MANAGER",
  "ROBOT_GATEWAY",
  "SYSTEM_WORKER",
];

// 断言 4:ApiError 必须带 traceId,呼应蓝图 12.4 的可观测性要求。
const sampleError: ApiError = {
  code: "SESSION_NOT_FOUND",
  message: "session not found",
  traceId: "trace-abc",
};

void sampleSession;
void sampleManifest;
void roles;
void sampleError;
