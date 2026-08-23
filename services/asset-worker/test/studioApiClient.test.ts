import { afterEach, describe, expect, it, vi } from "vitest";
import { StudioApiClient } from "../src/studioApiClient.js";

/**
 * 回归测试(2026-08-20,真实容器长时间运行后用真实千万级点云测试时复现):
 * StudioApiClient 曾经把 dev token 缓存在内存里,容器跑几个小时后(dev token
 * 早已过期)所有后续 updateAssetManifest 调用都会 401——因为 ensureToken()
 * 命中缓存,永远不重新签发。修复后每次调用都重新签发,不缓存。
 */
describe("StudioApiClient", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("requests a fresh token on every call instead of caching it", async () => {
    let tokenCounter = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url.endsWith("/api/v1/dev/tokens")) {
        tokenCounter += 1;
        return new Response(JSON.stringify({ token: `token-${tokenCounter}` }), { status: 200 });
      }
      if (url.includes("/manifest")) {
        const authHeader = (init?.headers as Record<string, string>)?.Authorization;
        expect(authHeader).toBe(`Bearer token-${tokenCounter}`);
        return new Response(null, { status: 200 });
      }
      throw new Error(`unexpected fetch: ${url}`);
    });
    vi.stubGlobal("fetch", fetchMock);

    const client = new StudioApiClient({ baseUrl: "http://studio-api:8080" });
    await client.updateAssetManifest("asset-1", "s3://bucket/manifest-1.json");
    await client.updateAssetManifest("asset-2", "s3://bucket/manifest-2.json");

    // 两次 updateAssetManifest 各自触发一次 /api/v1/dev/tokens 签发,
    // 证明没有缓存复用同一个(可能已过期的)token。
    expect(tokenCounter).toBe(2);
  });

  it("throws when the manifest update is rejected (e.g. expired token → 401)", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        if (url.endsWith("/api/v1/dev/tokens")) {
          return new Response(JSON.stringify({ token: "expired-token" }), { status: 200 });
        }
        return new Response(null, { status: 401 });
      }),
    );

    const client = new StudioApiClient({ baseUrl: "http://studio-api:8080" });
    await expect(
      client.updateAssetManifest("asset-1", "s3://bucket/manifest.json"),
    ).rejects.toThrow(/401/);
  });
});
