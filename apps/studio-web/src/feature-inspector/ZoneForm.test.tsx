import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ZoneForm } from "./ZoneForm.js";

describe("ZoneForm", () => {
  afterEach(() => {
    cleanup();
  });

  it("create 模式缺 zoneType 阻止提交并提示", () => {
    const onSubmit = vi.fn();
    render(<ZoneForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));
    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("请选择区域类型");
  });

  it("填齐后 onSubmit 传 {zoneType, enabled:false, speedLimitKph:null}", () => {
    const onSubmit = vi.fn();
    render(<ZoneForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    (screen.getByLabelText("类型") as HTMLSelectElement).value = "NO_GO_ZONE";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    // 默认 enabled=true,取消勾选得到 false
    fireEvent.click(screen.getByLabelText("启用"));
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).toHaveBeenCalledWith({
      zoneType: "NO_GO_ZONE",
      enabled: false,
      speedLimitKph: null,
    });
  });

  it("edit 模式展示删除按钮并走二次确认", () => {
    const onDelete = vi.fn();
    render(
      <ZoneForm
        mode="edit"
        initialValues={{ zoneType: "SPEED_ZONE", enabled: true, speedLimitKph: 30 }}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
        onDelete={onDelete}
      />,
    );
    expect(screen.getByLabelText("类型")).toHaveValue("SPEED_ZONE");
    expect(screen.getByLabelText("启用")).toBeChecked();
    expect(screen.getByLabelText("限速(km/h)")).toHaveValue(30);

    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });

  it("speedLimitKph 留空 → null", () => {
    const onSubmit = vi.fn();
    render(<ZoneForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    (screen.getByLabelText("类型") as HTMLSelectElement).value = "NO_GO_ZONE";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    // speedLimitKph 不动,默认 null
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));
    expect(onSubmit).toHaveBeenCalledWith({
      zoneType: "NO_GO_ZONE",
      enabled: true,
      speedLimitKph: null,
    });
  });

  it("speedLimitKph 填数字 → number", () => {
    const onSubmit = vi.fn();
    render(<ZoneForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={vi.fn()} />);
    (screen.getByLabelText("类型") as HTMLSelectElement).value = "SPEED_ZONE";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    fireEvent.change(screen.getByLabelText("限速(km/h)"), { target: { value: "25" } });
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));
    expect(onSubmit).toHaveBeenCalledWith({
      zoneType: "SPEED_ZONE",
      enabled: true,
      speedLimitKph: 25,
    });
  });

  it("服务端错误不清空用户输入", () => {
    render(
      <ZoneForm
        mode="edit"
        initialValues={{ zoneType: "SLOW_ZONE", enabled: false, speedLimitKph: 15 }}
        errorMessage="区域与相邻通道存在禁行冲突"
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      />,
    );
    expect(screen.getByRole("alert")).toHaveTextContent("区域与相邻通道存在禁行冲突");
    expect(screen.getByLabelText("限速(km/h)")).toHaveValue(15);
  });
});
