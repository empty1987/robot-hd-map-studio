import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { ToolBar } from "./ToolBar.js";
import { useToolStore } from "./toolStore.js";

function resetStore() {
  act(() => {
    useToolStore.setState({
      mode: "select",
      selectedFeatureId: null,
      draft: null,
      channelDraftPoints: null,
      facilityDraftPoints: null,
      zoneDraftPoints: null,
      pickError: null,
    });
  });
}

describe("ToolBar", () => {
  afterEach(() => {
    cleanup();
    resetStore();
  });

  it("renders select/create-waypoint/create-channel/create-dock buttons, select active by default", () => {
    render(<ToolBar />);
    expect(screen.getByRole("button", { name: "选择" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "创建任务点" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByRole("button", { name: "创建通道" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByRole("button", { name: "创建停靠点" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByRole("button", { name: "创建设施线" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByRole("button", { name: "创建区域" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
  });

  it("clicking 创建任务点 switches the tool store mode", async () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建任务点" }).click();
    expect(useToolStore.getState().mode).toBe("create-waypoint");
  });

  it("clicking 创建通道 switches the tool store mode", async () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建通道" }).click();
    expect(useToolStore.getState().mode).toBe("create-channel");
  });

  it("clicking 创建停靠点 switches the tool store mode", () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建停靠点" }).click();
    expect(useToolStore.getState().mode).toBe("create-dock");
  });

  it("clicking 创建设施线 switches the tool store mode", () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建设施线" }).click();
    expect(useToolStore.getState().mode).toBe("create-facility");
  });

  it("clicking 创建区域 switches the tool store mode", () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建区域" }).click();
    expect(useToolStore.getState().mode).toBe("create-zone");
  });

  it("shows the pick error as an alert when set", () => {
    act(() => {
      useToolStore.getState().setPickError("无法确定落点");
    });
    render(<ToolBar />);
    expect(screen.getByRole("alert")).toHaveTextContent("无法确定落点");
  });
});
