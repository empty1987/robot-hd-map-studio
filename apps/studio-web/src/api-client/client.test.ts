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
});
