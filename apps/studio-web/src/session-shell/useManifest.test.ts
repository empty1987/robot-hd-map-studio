import { describe, expect, it } from "vitest";
import { ApiClientError } from "../api-client/errors.js";
import { manifestRetryDelay, shouldRetryManifestFetch } from "./useManifest.js";

describe("shouldRetryManifestFetch", () => {
  it("returns true for MANIFEST_NOT_READY errors", () => {
    const error = new ApiClientError({
      code: "MANIFEST_NOT_READY",
      message: "处理中",
      status: 409,
      traceId: "t1",
    });
    expect(shouldRetryManifestFetch(error)).toBe(true);
  });

  it("returns false for other ApiClientError codes", () => {
    const error = new ApiClientError({
      code: "SESSION_NOT_FOUND",
      message: "会话不存在",
      status: 404,
      traceId: "t1",
    });
    expect(shouldRetryManifestFetch(error)).toBe(false);
  });

  it("returns false for non-ApiClientError values", () => {
    expect(shouldRetryManifestFetch(new Error("boom"))).toBe(false);
  });
});

describe("manifestRetryDelay", () => {
  it("grows exponentially and caps at 30 seconds", () => {
    expect(manifestRetryDelay(0)).toBe(1000);
    expect(manifestRetryDelay(1)).toBe(2000);
    expect(manifestRetryDelay(4)).toBe(16000);
    expect(manifestRetryDelay(10)).toBe(30000);
  });
});
