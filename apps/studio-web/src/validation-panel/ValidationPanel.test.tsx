import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
import { type ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ValidationPanel } from "./ValidationPanel.js";
import { useCameraCommandStore } from "../scene-renderer/useCameraCommandStore.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { initialRevisionState } from "../revision-store/revisionReducers.js";

// mock triggerValidation:默认返回 PASSED 空问题
const mockTriggerValidation = vi.fn();
vi.mock("../api-client/validationApi.js", () => ({
  triggerValidation: (...args: unknown[]) => mockTriggerValidation(...args),
  listValidationIssues: vi.fn().mockResolvedValue([]),
}));

function resetStores() {
  useCameraCommandStore.setState({ focusTarget: null });
  useRevisionStore.setState({ ...initialRevisionState, revisionId: "rev-1", lockState: "held" });
}

function renderWithProviders(ui: ReactNode) {
  const queryClient = new QueryClient();
  return render(<QueryClientProvider client={queryClient}>{ui}</QueryClientProvider>);
}

describe("ValidationPanel", () => {
  afterEach(() => {
    cleanup();
    resetStores();
    vi.clearAllMocks();
  });

  it("未提交校验时显示提交按钮,锁未持有时按钮禁用", () => {
    // LockState 联合为 "idle" | "acquiring" | "held" | "conflict" | "lost";
    // "unavailable" 不在联合内,改用合法的非持锁值 "idle"(语义:未持锁 → 按钮禁用)。
    useRevisionStore.setState({ ...initialRevisionState, lockState: "idle" });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    const btn = screen.getByRole("button", { name: "提交校验" });
    expect(btn).toBeDisabled();
  });

  it("持锁时点击提交校验触发 triggerValidation,成功后显示 PASSED", async () => {
    resetStores();
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "PASSED",
      summary: { blockingCount: 0, warningCount: 0, byLayer: {} },
    });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    screen.getByRole("button", { name: "提交校验" }).click();

    // PASSED 徽章出现 + 复检按钮(复检=再次提交)
    expect(await screen.findByText("通过")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "复检" })).toBeInTheDocument();
  });

  it("BLOCKED 时列出问题,点击问题行触发相机聚焦", async () => {
    resetStores();
    const issue = {
      id: "i1",
      validationRunId: "run-1",
      code: "TOPO-201",
      severity: "BLOCKING",
      message: "通道端点孤立",
      featureId: "feature-1",
      anchor: { x: 5, y: 6, z: 0 },
    };
    // 先让 trigger 返回 BLOCKED run,再让 issues 返回该问题
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "BLOCKED",
      summary: { blockingCount: 1, warningCount: 0, byLayer: { TOPO: 1 } },
    });
    const { listValidationIssues } = await import("../api-client/validationApi.js");
    (listValidationIssues as unknown as ReturnType<typeof vi.fn>).mockResolvedValue([issue]);

    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);
    screen.getByRole("button", { name: "提交校验" }).click();

    const row = await screen.findByText("TOPO-201");
    row.click();

    const target = useCameraCommandStore.getState().focusTarget;
    expect(target).toEqual({
      anchor: { x: 5, y: 6, z: 0 },
      featureId: "feature-1",
    });
  });

  it("FAILED 时显示校验失败提示", async () => {
    resetStores();
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "FAILED",
      summary: { blockingCount: 0, warningCount: 0, byLayer: {} },
    });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    screen.getByRole("button", { name: "提交校验" }).click();

    expect(await screen.findByText("校验失败")).toBeInTheDocument();
  });
});
