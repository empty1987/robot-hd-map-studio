import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DockForm } from "./DockForm.js";

describe("DockForm", () => {
  afterEach(() => {
    cleanup();
  });

  it("renders with sensible defaults for a new dock", () => {
    render(<DockForm mode="create" errorMessage={null} onSubmit={vi.fn()} onCancel={vi.fn()} />);
    expect(screen.getByTestId("dock-form")).toBeInTheDocument();
    expect(screen.getByLabelText("航向角(度)")).toHaveValue(0);
    expect(screen.getByLabelText("安全距离(米)")).toHaveValue(1.5);
    expect(screen.getByLabelText("定位锚点")).not.toBeChecked();
  });

  it("blocks submit when dockType is not selected", () => {
    const onSubmit = vi.fn();
    render(<DockForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));
    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("请选择停靠点类型");
  });

  it("submits with the selected type, heading, clearance, and anchor flag", () => {
    const onSubmit = vi.fn();
    render(<DockForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    (screen.getByLabelText("类型") as HTMLSelectElement).value = "CHARGING";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    fireEvent.click(screen.getByLabelText("定位锚点"));
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).toHaveBeenCalledWith({
      dockType: "CHARGING",
      headingDeg: 0,
      clearanceMeters: 1.5,
      isLocalizationAnchor: true,
    });
  });

  it("pre-fills from initialValues in edit mode and shows a delete confirmation", () => {
    const onDelete = vi.fn();
    render(
      <DockForm
        mode="edit"
        initialValues={{
          dockType: "PARKING",
          headingDeg: 90,
          clearanceMeters: 2,
          isLocalizationAnchor: false,
        }}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
        onDelete={onDelete}
      />,
    );
    expect(screen.getByLabelText("安全距离(米)")).toHaveValue(2);
    expect(screen.getByLabelText("定位锚点")).not.toBeChecked();

    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });

  it("shows a server-side error message without clearing user input", () => {
    render(
      <DockForm
        mode="edit"
        initialValues={{
          dockType: "CHARGING",
          headingDeg: 90,
          clearanceMeters: 2,
          isLocalizationAnchor: true,
        }}
        errorMessage="缺少必填属性: clearanceMeters"
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      />,
    );
    expect(screen.getByRole("alert")).toHaveTextContent("缺少必填属性: clearanceMeters");
    expect(screen.getByLabelText("安全距离(米)")).toHaveValue(2);
  });
});
