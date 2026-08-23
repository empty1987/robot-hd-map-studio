import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ChannelForm } from "./ChannelForm.js";

describe("ChannelForm", () => {
  afterEach(() => {
    cleanup();
  });

  it("renders with sensible defaults for a new channel", () => {
    render(
      <ChannelForm mode="create" errorMessage={null} onSubmit={vi.fn()} onCancel={vi.fn()} />,
    );
    expect(screen.getByTestId("channel-form")).toBeInTheDocument();
    expect(screen.getByLabelText("宽度(米)")).toHaveValue(2);
    expect(screen.getByLabelText("限速(km/h)")).toHaveValue(5);
    expect(screen.getByLabelText("启用")).toBeChecked();
  });

  it("blocks submit when direction is not selected", () => {
    const onSubmit = vi.fn();
    render(<ChannelForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));
    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("请选择方向");
  });

  it("submits with the selected direction and default width/speed/enabled", () => {
    const onSubmit = vi.fn();
    render(<ChannelForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    (screen.getByLabelText("方向") as HTMLSelectElement).value = "BIDIRECTIONAL";
    screen.getByLabelText("方向").dispatchEvent(new Event("change", { bubbles: true }));
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).toHaveBeenCalledWith({
      direction: "BIDIRECTIONAL",
      widthMeters: 2,
      speedLimitKph: 5,
      enabled: true,
    });
  });

  it("pre-fills from initialValues in edit mode and shows a delete confirmation", () => {
    const onDelete = vi.fn();
    render(
      <ChannelForm
        mode="edit"
        initialValues={{ direction: "FORWARD", widthMeters: 3, speedLimitKph: 10, enabled: false }}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
        onDelete={onDelete}
      />,
    );
    expect(screen.getByLabelText("宽度(米)")).toHaveValue(3);
    expect(screen.getByLabelText("启用")).not.toBeChecked();

    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });

  it("shows a server-side error message without clearing user input", () => {
    render(
      <ChannelForm
        mode="edit"
        initialValues={{ direction: "FORWARD", widthMeters: 3, speedLimitKph: 10, enabled: true }}
        errorMessage="缺少必填属性: enabled"
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      />,
    );
    expect(screen.getByRole("alert")).toHaveTextContent("缺少必填属性: enabled");
    expect(screen.getByLabelText("宽度(米)")).toHaveValue(3);
  });
});
