import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FacilityForm } from "./FacilityForm.js";

describe("FacilityForm", () => {
  afterEach(() => {
    cleanup();
  });

  it("create 模式提交时缺 facilityType 阻止并提示", () => {
    const onSubmit = vi.fn();
    render(<FacilityForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />);
    fireEvent.click(screen.getByRole("button", { name: /确认|创建/ }));
    expect(onSubmit).not.toHaveBeenCalled();
  });
  it("填齐字段后调用 onSubmit", () => {
    const onSubmit = vi.fn();
    render(<FacilityForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />);
    // 选 facilityType
    fireEvent.change(screen.getByLabelText(/类型/), { target: { value: "STOP_LINE" } });
    fireEvent.click(screen.getByRole("button", { name: /确认|创建/ }));
    expect(onSubmit).toHaveBeenCalledWith({ facilityType: "STOP_LINE", riskLevel: "LOW" });
  });
  it("edit 模式展示 onDelete 按钮", () => {
    render(
      <FacilityForm mode="edit" errorMessage={null} onSubmit={() => {}} onCancel={() => {}} onDelete={() => {}} />,
    );
    expect(screen.getByRole("button", { name: /删除/ })).toBeInTheDocument();
  });
});
