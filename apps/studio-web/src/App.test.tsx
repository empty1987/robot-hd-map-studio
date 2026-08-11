import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import App from "./App.js";

function setUrl(path: string) {
  window.history.pushState(null, "", path);
}

describe("App", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setUrl("/");
  });

  it("shows an error for a URL missing sessionId/token", () => {
    setUrl("/");
    render(<App />);
    expect(screen.getByRole("alert")).toHaveTextContent("无效的会话链接");
  });

  it("shows a blocked state when the session request is forbidden", async () => {
    setUrl("/session/s1?token=tok");
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "t1" }), {
          status: 403,
        }),
      ),
    );

    render(<App />);

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
  });

  it("shows a processing state while the manifest is not ready", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(
          JSON.stringify({ code: "MANIFEST_NOT_READY", message: "处理中", traceId: "t1" }),
          { status: 409 },
        );
      }
      return new Response(
        JSON.stringify({
          id: "s1",
          projectId: "p1",
          status: "ASSET_INGESTED",
          createdAt: "2026-08-10T00:00:00Z",
        }),
        { status: 200 },
      );
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("点云正在处理中"), {
      timeout: 5_000,
    });
  });
});
