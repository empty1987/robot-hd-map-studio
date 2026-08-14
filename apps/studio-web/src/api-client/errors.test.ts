import { describe, expect, it } from "vitest";
import { ApiClientError, describeApiError } from "./errors.js";

function errorWithCode(code: Parameters<typeof describeApiError>[0]["code"]): ApiClientError {
  return new ApiClientError({ code, message: "x", status: 409, traceId: null });
}

describe("describeApiError", () => {
  it("maps LOCK_CONFLICT to a read-only-degrade message", () => {
    expect(describeApiError(errorWithCode("LOCK_CONFLICT"))).toContain("只读");
  });

  it("maps REVISION_CONFLICT to a version-sync message", () => {
    expect(describeApiError(errorWithCode("REVISION_CONFLICT"))).toContain("最新版本");
  });

  it("maps FEATURE_VALIDATION_ERROR to a validation message", () => {
    expect(describeApiError(errorWithCode("FEATURE_VALIDATION_ERROR"))).toContain("不合法");
  });

  it("maps FEATURE_CONFLICT to an id-conflict message", () => {
    expect(describeApiError(errorWithCode("FEATURE_CONFLICT"))).toContain("ID 冲突");
  });

  it("still maps pre-existing codes (no regression)", () => {
    expect(describeApiError(errorWithCode("UNAUTHORIZED"))).toContain("登录状态无效");
  });
});
