import type { ErrorCode } from "@hdmap/contracts";

/** api-client 抛出的统一错误类型:包装服务端 ApiError 或网络层失败。 */
export class ApiClientError extends Error {
  readonly code: ErrorCode | "NETWORK_ERROR";
  readonly status: number | null;
  readonly traceId: string | null;

  constructor(params: {
    code: ErrorCode | "NETWORK_ERROR";
    message: string;
    status: number | null;
    traceId: string | null;
  }) {
    super(params.message);
    this.name = "ApiClientError";
    this.code = params.code;
    this.status = params.status;
    this.traceId = params.traceId;
  }
}

/** 把 ApiClientError 映射为面向用户的中文提示。 */
export function describeApiError(error: ApiClientError): string {
  switch (error.code) {
    case "UNAUTHORIZED":
      return "登录状态无效,请重新获取访问链接";
    case "FORBIDDEN":
      return "当前账号无权限访问此会话";
    case "SESSION_NOT_FOUND":
      return "会话不存在";
    case "PROJECT_NOT_FOUND":
      return "项目不存在";
    case "ASSET_NOT_FOUND":
      return "点云资产不存在";
    case "ASSET_HASH_MISMATCH":
      return "点云资产哈希校验失败";
    case "ASSET_COORDINATE_ORIGIN_MISSING":
      return "点云资产缺少坐标基准";
    case "ASSET_INCOMPLETE":
      return "点云资产信息不完整";
    case "MANIFEST_NOT_READY":
      return "点云正在处理中";
    case "LOCK_CONFLICT":
      return "编辑锁被占用,已切换为只读模式";
    case "REVISION_CONFLICT":
      return "草稿已被更新,正在同步最新版本";
    case "FEATURE_VALIDATION_ERROR":
      return "对象属性或几何不合法,请检查后重新提交";
    case "FEATURE_CONFLICT":
      return "对象 ID 冲突,请刷新页面后重试";
    case "VALIDATION_ERROR":
      return "请求参数校验失败";
    case "INTERNAL_ERROR":
      return "服务端内部错误";
    case "NETWORK_ERROR":
      return "网络连接失败,请检查网络后重试";
    default:
      return "发生未知错误";
  }
}
