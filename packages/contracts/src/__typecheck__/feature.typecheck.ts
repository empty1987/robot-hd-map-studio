import type {
  EditOperationInput,
  FeatureRelation,
  SemanticFeature,
  SubmitOperationsRequest,
} from "../index.js";

// 断言 1:SemanticFeature 的 geometry/properties 是自由格式对象,
// FeatureModule 只做结构性校验,不在契约层限定具体子类型的字段形状。
const sampleFeature: SemanticFeature = {
  id: "11111111-1111-1111-1111-111111111111",
  revisionId: "22222222-2222-2222-2222-222222222222",
  featureType: "CHANNEL",
  geometry: {
    type: "LineString",
    coordinates: [
      [0, 0, 0],
      [10, 0, 0],
    ],
  },
  properties: {
    direction: "BIDIRECTIONAL",
    widthMeters: 2.5,
    speedLimitKph: 5,
    enabled: true,
  },
  createdAt: "2026-08-13T00:00:00Z",
  updatedAt: "2026-08-13T00:00:00Z",
};

// 断言 2:FeatureRelation 携带 fromFeatureId/toFeatureId,关系本身不描述几何。
const sampleRelation: FeatureRelation = {
  id: "33333333-3333-3333-3333-333333333333",
  revisionId: sampleFeature.revisionId,
  relationType: "CONNECTS",
  fromFeatureId: sampleFeature.id,
  toFeatureId: "44444444-4444-4444-4444-444444444444",
  createdAt: "2026-08-13T00:00:00Z",
};

// 断言 3:批次提交复用 M1-1 已有的 SubmitOperationsRequest/EditOperationInput,
// 不需要 FeatureModule 自己的包装类型——type 取本模块定义的 5 种值之一,
// payload 是自由格式对象。
const createFeatureOp: EditOperationInput = {
  operationId: "55555555-5555-5555-5555-555555555555",
  type: "CREATE_FEATURE",
  payload: {
    featureId: sampleFeature.id,
    featureType: "CHANNEL",
    geometry: sampleFeature.geometry,
    properties: sampleFeature.properties,
  },
};
const sampleRequest: SubmitOperationsRequest = {
  expectedVersion: 0,
  operations: [createFeatureOp],
};

void sampleFeature;
void sampleRelation;
void sampleRequest;
