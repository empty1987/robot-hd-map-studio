import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import App from "./App.js";
import { useRevisionStore } from "./revision-store/useRevisionStore.js";

// SceneCanvas 依赖真实 WebGLRenderer,jsdom 没有 WebGL 上下文——这里只关心
// App.tsx 根据 lockState 做的条件渲染(是否显示编辑工具),不关心 Three.js 渲染本身
// (那部分由 Task 9 的 Playwright e2e 覆盖,与 SceneCanvas.tsx 现有的不写组件测试的约定一致)。
vi.mock("./scene-renderer/SceneCanvas.js", () => ({
  SceneCanvas: () => <div data-testid="scene-canvas-stub" />,
}));

const minimalManifest = {
  pointCloudAssetId: "asset-1",
  srid: 4547,
  origin: { srid: 4547, x: 0, y: 0, z: 0 },
  chunks: [],
  trajectory: [],
};

const sessionBody = {
  id: "s1",
  projectId: "p1",
  status: "ASSET_INGESTED",
  createdAt: "2026-08-10T00:00:00Z",
};

function setUrl(path: string) {
  window.history.pushState(null, "", path);
}

describe("App", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setUrl("/");
    useRevisionStore.getState().teardown();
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
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({ code: "LOCK_CONFLICT", message: "占用", traceId: "t1" }),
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

  it("renders editor tools once the manifest loads and the edit lock is held", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(JSON.stringify(minimalManifest), { status: 200 });
      }
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({
            revisionId: "rev-1",
            lockToken: "lock-1",
            expiresAt: "2026-08-15T00:00:45Z",
            version: 0,
          }),
          { status: 200 },
        );
      }
      if (url.includes("/features")) {
        return new Response(JSON.stringify([]), { status: 200 });
      }
      return new Response(JSON.stringify(sessionBody), { status: 200 });
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() => expect(screen.getByTestId("tool-bar")).toBeInTheDocument());
    expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("持有中");
  });

  it("hides editor tools and shows a read-only status when the edit lock is unavailable", async () => {
    setUrl("/session/s1?token=tok");
    const fetchMock = vi.fn(async (url: string) => {
      if (url.includes("point-cloud/manifest")) {
        return new Response(JSON.stringify(minimalManifest), { status: 200 });
      }
      if (url.includes("/revision/lock")) {
        return new Response(
          JSON.stringify({ code: "LOCK_CONFLICT", message: "占用", traceId: "t1" }),
          { status: 409 },
        );
      }
      return new Response(JSON.stringify(sessionBody), { status: 200 });
    });
    vi.stubGlobal("fetch", fetchMock);

    render(<App />);

    await waitFor(() =>
      expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("只读"),
    );
    expect(screen.queryByTestId("tool-bar")).not.toBeInTheDocument();
  });
});
