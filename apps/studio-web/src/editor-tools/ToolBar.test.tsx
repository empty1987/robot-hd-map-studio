import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { ToolBar } from "./ToolBar.js";
import { useToolStore } from "./toolStore.js";

describe("ToolBar", () => {
  afterEach(() => {
    cleanup();
    act(() => {
      useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    });
  });

  it("renders select and create-waypoint buttons, select active by default", () => {
    render(<ToolBar />);
    expect(screen.getByRole("button", { name: "选择" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "创建任务点" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
  });

  it("clicking 创建任务点 switches the tool store mode", async () => {
    render(<ToolBar />);
    screen.getByRole("button", { name: "创建任务点" }).click();
    expect(useToolStore.getState().mode).toBe("create-waypoint");
  });

  it("shows the pick error as an alert when set", () => {
    act(() => {
      useToolStore.getState().setPickError("无法确定落点");
    });
    render(<ToolBar />);
    expect(screen.getByRole("alert")).toHaveTextContent("无法确定落点");
  });
});
