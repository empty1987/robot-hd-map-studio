// 唯一的类型出口:所有跨包共享类型都从这里导出,
// 具体字段定义来自 openapi-typescript 生成的 generated/schema.d.ts,
// 本文件只做别名转换,禁止手写重复字段。
import type { components } from "./generated/schema.js";

export type Role = components["schemas"]["Role"];
export type SessionStatus = components["schemas"]["SessionStatus"];
export type ErrorCode = components["schemas"]["ErrorCode"];
export type ApiError = components["schemas"]["ApiError"];
export type CoordinateOrigin = components["schemas"]["CoordinateOrigin"];
export type MapProject = components["schemas"]["MapProject"];
export type MapSession = components["schemas"]["MapSession"];
export type PointCloudAsset = components["schemas"]["PointCloudAsset"];
export type PotreeAssetLocation = components["schemas"]["PotreeAssetLocation"];
export type TrajectoryKeyframe = components["schemas"]["TrajectoryKeyframe"];
export type PointCloudManifest = components["schemas"]["PointCloudManifest"];
export type RegisterPointCloudAssetRequest =
  components["schemas"]["RegisterPointCloudAssetRequest"];
export type CreateMapProjectRequest =
  components["schemas"]["CreateMapProjectRequest"];
export type CreateMapSessionRequest =
  components["schemas"]["CreateMapSessionRequest"];
export type MapRevision = components["schemas"]["MapRevision"];
export type AcquireLockResponse = components["schemas"]["AcquireLockResponse"];
export type EditOperationInput = components["schemas"]["EditOperationInput"];
export type SubmitOperationsRequest =
  components["schemas"]["SubmitOperationsRequest"];
export type SubmitOperationsResponse =
  components["schemas"]["SubmitOperationsResponse"];
export type SemanticFeature = components["schemas"]["SemanticFeature"];
export type FeatureRelation = components["schemas"]["FeatureRelation"];
export type ValidationSummary = components["schemas"]["ValidationSummary"];
export type ValidationRun = components["schemas"]["ValidationRun"];
export type ValidationIssueAnchor = components["schemas"]["ValidationIssueAnchor"];
export type ValidationIssue = components["schemas"]["ValidationIssue"];
