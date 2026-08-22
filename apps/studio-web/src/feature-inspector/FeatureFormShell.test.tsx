import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FeatureFormShell } from "./FeatureFormShell.js";

describe("FeatureFormShell", () => {
  afterEach(() => {
    cleanup();
  });

  it("renders children inside a form tagged with testId", () => {
    render(
      <FeatureFormShell
        testId="test-form"
        mode="create"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      >
        <label>字段 A</label>
      </FeatureFormShell>,
    );
    expect(screen.getByTestId("test-form")).toBeInTheDocument();
    expect(screen.getByText("字段 A")).toBeInTheDocument();
  });

  it("shows 确认创建 in create mode and 保存 in edit mode", () => {
    const { rerender } = render(
      <FeatureFormShell
        testId="test-form"
        mode="create"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      >
        <span />
      </FeatureFormShell>,
    );
    expect(screen.getByRole("button", { name: "确认创建" })).toBeInTheDocument();

    rerender(
      <FeatureFormShell
        testId="test-form"
        mode="edit"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      >
        <span />
      </FeatureFormShell>,
    );
    expect(screen.getByRole("button", { name: "保存" })).toBeInTheDocument();
  });

  it("shows both validationError and errorMessage as separate alerts when both are set", () => {
    render(
      <FeatureFormShell
        testId="test-form"
        mode="create"
        validationError="字段缺失"
        errorMessage="服务端拒绝"
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      >
        <span />
      </FeatureFormShell>,
    );
    const alerts = screen.getAllByRole("alert");
    expect(alerts).toHaveLength(2);
    expect(alerts[0]).toHaveTextContent("字段缺失");
    expect(alerts[1]).toHaveTextContent("服务端拒绝");
  });

  it("calls onCancel when 取消 is clicked", () => {
    const onCancel = vi.fn();
    render(
      <FeatureFormShell
        testId="test-form"
        mode="create"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={onCancel}
      >
        <span />
      </FeatureFormShell>,
    );
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    expect(onCancel).toHaveBeenCalled();
  });

  it("does not render a delete button when onDelete is not provided", () => {
    render(
      <FeatureFormShell
        testId="test-form"
        mode="edit"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
      >
        <span />
      </FeatureFormShell>,
    );
    expect(screen.queryByRole("button", { name: "删除" })).not.toBeInTheDocument();
  });

  it("requires a two-step confirmation before calling onDelete", () => {
    const onDelete = vi.fn();
    render(
      <FeatureFormShell
        testId="test-form"
        mode="edit"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
        onDelete={onDelete}
      >
        <span />
      </FeatureFormShell>,
    );
    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    expect(onDelete).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });

  it("does not render a delete button in create mode even if onDelete is provided", () => {
    render(
      <FeatureFormShell
        testId="test-form"
        mode="create"
        validationError={null}
        errorMessage={null}
        onSubmit={vi.fn()}
        onCancel={vi.fn()}
        onDelete={vi.fn()}
      >
        <span />
      </FeatureFormShell>,
    );
    expect(screen.queryByRole("button", { name: "删除" })).not.toBeInTheDocument();
  });
});
