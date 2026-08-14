import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import { ApiClientError } from "./errors.js";

describe("ApiClient", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("injects Authorization header and returns parsed JSON on success", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ id: "session-1" }), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    const result = await client.get<{ id: string }>("/map-sessions/session-1");

    expect(result).toEqual({ id: "session-1" });
    expect(fetchMock).toHaveBeenCalledWith("http://api.test/map-sessions/session-1", {
      headers: { Authorization: "Bearer tok-123" },
    });
  });

  it("throws ApiClientError with server code/message/traceId on non-2xx JSON error", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "trace-1" }), {
        status: 403,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "FORBIDDEN",
      status: 403,
      traceId: "trace-1",
    });
  });

  it("throws ApiClientError with NETWORK_ERROR code when fetch itself rejects", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("Failed to fetch")));

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "NETWORK_ERROR",
    });
  });

  it("throws ApiClientError instances specifically", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("boom")));
    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/x")).rejects.toBeInstanceOf(ApiClientError);
  });

  it("throws ApiClientError with NETWORK_ERROR when success response body is not valid JSON", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response("not json", { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "NETWORK_ERROR",
      status: 200,
    });
  });

  it("throws ApiClientError with NETWORK_ERROR when error response body is not valid JSON", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response("error text", { status: 500 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.get("/map-sessions/session-1")).rejects.toMatchObject({
      code: "NETWORK_ERROR",
      status: 500,
    });
  });

  it("post sends JSON body with extra headers and returns parsed JSON", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ ok: true }), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    const result = await client.post<{ ok: boolean }>(
      "/map-revisions/rev-1/feature-operations",
      { expectedVersion: 0, operations: [] },
      { "X-Lock-Token": "lock-1" },
    );

    expect(result).toEqual({ ok: true });
    expect(fetchMock).toHaveBeenCalledWith(
      "http://api.test/map-revisions/rev-1/feature-operations",
      {
        method: "POST",
        headers: {
          Authorization: "Bearer tok-123",
          "Content-Type": "application/json",
          "X-Lock-Token": "lock-1",
        },
        body: JSON.stringify({ expectedVersion: 0, operations: [] }),
      },
    );
  });

  it("post throws ApiClientError on non-2xx JSON error", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "LOCK_CONFLICT", message: "锁冲突", traceId: "t1" }), {
        status: 409,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.post("/map-sessions/s1/revision/lock", {})).rejects.toMatchObject({
      code: "LOCK_CONFLICT",
      status: 409,
    });
  });

  it("del sends DELETE with extra headers and resolves on 204", async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });
    await client.del("/map-revisions/rev-1/lock", { "X-Lock-Token": "lock-1" });

    expect(fetchMock).toHaveBeenCalledWith("http://api.test/map-revisions/rev-1/lock", {
      method: "DELETE",
      headers: { Authorization: "Bearer tok-123", "X-Lock-Token": "lock-1" },
    });
  });

  it("del throws ApiClientError on non-2xx response", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "REVISION_NOT_FOUND", message: "草稿不存在", traceId: null }), {
        status: 404,
      }),
    );
    vi.stubGlobal("fetch", fetchMock);

    const client = new ApiClient({ baseUrl: "http://api.test", token: "tok-123" });

    await expect(client.del("/map-revisions/missing/lock")).rejects.toMatchObject({
      code: "REVISION_NOT_FOUND",
      status: 404,
    });
  });
});
