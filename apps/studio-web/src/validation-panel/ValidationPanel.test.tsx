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

  it("FAILED 时显示校验失败提示,按钮文案改为'重试'(spec 第 118 行要求)", async () => {
    resetStores();
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "FAILED",
      summary: { blockingCount: 0, warningCount: 0, byLayer: {} },
    });
    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);

    screen.getByRole("button", { name: "提交校验" }).click();

    expect(await screen.findByText("校验失败")).toBeInTheDocument();
    // FAILED 态按钮文案应切换为"重试"
    expect(screen.getByRole("button", { name: "重试" })).toBeInTheDocument();
  });

  it("featureId 为 null 的 issue 点击后 focusTarget.featureId 为 null,不触发 selectFeature", async () => {
    resetStores();
    // featureId 在 JSON 序列化时为 null(contracts 允许 string | null | undefined)
    const issue = {
      id: "i-null",
      validationRunId: "run-1",
      code: "INPUT-001",
      severity: "BLOCKING",
      message: "坐标基准缺失",
      featureId: null,
      anchor: { x: 1, y: 2, z: 3 },
    };
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "BLOCKED",
      summary: { blockingCount: 1, warningCount: 0, byLayer: { INPUT: 1 } },
    });
    const { listValidationIssues } = await import("../api-client/validationApi.js");
    (listValidationIssues as unknown as ReturnType<typeof vi.fn>).mockResolvedValue([issue]);

    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);
    screen.getByRole("button", { name: "提交校验" }).click();

    const row = await screen.findByText("INPUT-001");
    row.click();

    const target = useCameraCommandStore.getState().focusTarget;
    // featureId 为 null 时不触发 selectFeature,focusTarget.featureId 应为 null
    expect(target).toEqual({
      anchor: { x: 1, y: 2, z: 3 },
      featureId: null,
    });
  });

  it("问题列表按 severity 排序:BLOCKING 排前,WARNING 排后", async () => {
    resetStores();
    // 故意把 WARNING 放在 BLOCKING 前面,验证排序后 BLOCKING 仍排前
    const issues = [
      {
        id: "i-warn",
        validationRunId: "run-1",
        code: "GEOM-101",
        severity: "WARNING",
        message: "区域几何轻微自交",
        featureId: "feature-warn",
        anchor: { x: 0, y: 0, z: 0 },
      },
      {
        id: "i-block",
        validationRunId: "run-1",
        code: "TOPO-201",
        severity: "BLOCKING",
        message: "通道端点孤立",
        featureId: "feature-block",
        anchor: { x: 1, y: 1, z: 1 },
      },
    ];
    mockTriggerValidation.mockResolvedValue({
      id: "run-1",
      status: "BLOCKED",
      summary: { blockingCount: 1, warningCount: 1, byLayer: { TOPO: 1, GEOM: 1 } },
    });
    const { listValidationIssues } = await import("../api-client/validationApi.js");
    (listValidationIssues as unknown as ReturnType<typeof vi.fn>).mockResolvedValue(issues);

    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);
    screen.getByRole("button", { name: "提交校验" }).click();

    const rows = await screen.findAllByTestId("issue-row");
    // 排序后 BLOCKING(TOPO-201)应排首位,WARNING(GEOM-101)排次位
    expect(rows[0].textContent).toContain("TOPO-201");
    expect(rows[1].textContent).toContain("GEOM-101");
  });

  // 网络错误通道(全分支审查 MEDIUM):trigger 失败时 run 仍为 undefined,
  // 后端未返回终态,需单独提示用户"提交校验失败",避免"点了没反应"。
  it("提交校验网络失败时显示提交校验失败提示", async () => {
    resetStores();
    // triggerValidation reject 模拟网络/HTTP 错误(ApiClientError 或通用 Error)
    mockTriggerValidation.mockRejectedValue(new Error("网络断开"));

    renderWithProviders(<ValidationPanel sessionId="s1" token="t1" />);
    screen.getByRole("button", { name: "提交校验" }).click();

    // 网络错误提示出现(非 ApiClientError 走"发生未知错误"分支)
    expect(await screen.findByText(/提交校验失败/)).toBeInTheDocument();
    // run 仍 undefined,按钮文案保持"提交校验"(未拿到终态)
    expect(screen.getByRole("button", { name: "提交校验" })).toBeInTheDocument();
  });
});
