import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClientError } from "../api-client/errors.js";
import { manifestRetryDelay, shouldRetryManifestFetch, useManifest } from "./useManifest.js";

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

describe("useManifest", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  function renderManifestHook(sessionId: string = "s1", token: string = "tok") {
    // 构造 QueryClientProvider，关键是设置 retry 不被默认值覆盖
    const queryClient = new QueryClient({
      defaultOptions: {
        queries: {
          retry: false,
          retryDelay: 0,
        },
      },
    });

    function wrapper({ children }: { children: ReactNode }) {
      return createElement(QueryClientProvider, { client: queryClient }, children);
    }

    return renderHook(() => useManifest(sessionId, token), { wrapper });
  }

  it("retries on 409 MANIFEST_NOT_READY and succeeds on third attempt", async () => {
    const successData = {
      pointCloudAssetId: "asset-1",
      srid: 4547,
      origin: { srid: 4547, x: 1.0, y: 2.0, z: 3.0 },
    };

    // 前两次返回 409，第三次返回 200
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ code: "MANIFEST_NOT_READY", message: "处理中", traceId: "t1" }), {
        status: 409,
      }),
    );

    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ code: "MANIFEST_NOT_READY", message: "处理中", traceId: "t1" }), {
        status: 409,
      }),
    );

    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify(successData), {
        status: 200,
      }),
    );

    const { result } = renderManifestHook();

    // 初始状态是 isLoading
    expect(result.current.isLoading).toBe(true);
    expect(result.current.data).toBeUndefined();
    expect(result.current.error).toBeNull();

    // 等待重试完成并最终成功（约 3-4 秒：1s + 2s + 一点处理时间）
    // 注意：这里使用真实时间而非假定时器，因为 TanStack Query 的重试机制
    // 与假定时器有已知的兼容性问题
    await waitFor(
      () => {
        expect(result.current.isLoading).toBe(false);
        expect(result.current.data).toEqual(successData);
        expect(result.current.error).toBeNull();
      },
      { timeout: 8000 },
    );

    // 验证 fetch 确实被调用了 3 次，证明重试确实发生
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it("does not retry on non-409 errors like 403", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "t1" }), {
        status: 403,
      }),
    );

    const { result } = renderManifestHook();

    // 初始状态是 isLoading
    expect(result.current.isLoading).toBe(true);

    // 等待错误态（应该很快，因为 403 不重试）
    await waitFor(
      () => {
        expect(result.current.isLoading).toBe(false);
        expect(result.current.error).not.toBeNull();
      },
      { timeout: 2000 },
    );

    // 验证 fetch 只被调用了 1 次（没有重试），证明非 409 错误不重试
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(result.current.error?.code).toBe("FORBIDDEN");
  });
});
