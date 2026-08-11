import type { ReactElement } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { SessionShell } from "./SessionShell.js";

function renderWithQueryClient(ui: ReactElement) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={queryClient}>{ui}</QueryClientProvider>);
}

describe("SessionShell", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("renders loading state before session data arrives", () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(() => new Promise(() => {})),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    expect(screen.getByRole("status")).toHaveTextContent("正在加载会话");
  });

  it("renders blocked error state on 403 without rendering children", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: "FORBIDDEN", message: "无权限", traceId: "t1" }), {
          status: 403,
        }),
      ),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
    expect(screen.getByTestId("session-error")).toHaveTextContent("无权限访问");
    expect(screen.queryByText("子内容")).not.toBeInTheDocument();
  });

  it("renders blocked error state on 401 without rendering children", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: "UNAUTHORIZED", message: "令牌无效", traceId: "t1" }), {
          status: 401,
        }),
      ),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
    expect(screen.getByTestId("session-error")).toHaveTextContent("登录状态无效");
    expect(screen.queryByText("子内容")).not.toBeInTheDocument();
  });

  it("renders blocked error state on network error without rendering children", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockRejectedValue(new TypeError("Network error")),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {() => <div>子内容</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByTestId("session-error")).toBeInTheDocument());
    expect(screen.getByTestId("session-error")).toHaveTextContent("网络连接失败");
    expect(screen.queryByText("子内容")).not.toBeInTheDocument();
  });

  it("renders children with session data on success", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            id: "s1",
            projectId: "p1",
            status: "ASSET_INGESTED",
            createdAt: "2026-08-10T00:00:00Z",
          }),
          { status: 200 },
        ),
      ),
    );

    renderWithQueryClient(
      <SessionShell sessionId="s1" token="tok">
        {(session) => <div>会话:{session.id}</div>}
      </SessionShell>,
    );

    await waitFor(() => expect(screen.getByText("会话:s1")).toBeInTheDocument());
  });
});
