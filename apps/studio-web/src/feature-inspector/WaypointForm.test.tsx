import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { WaypointForm } from "./WaypointForm.js";

describe("WaypointForm", () => {
  afterEach(cleanup);

  it("blocks submit and shows a validation message when required fields are missing", () => {
    const onSubmit = vi.fn();
    render(
      <WaypointForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />,
    );

    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent(/任务类型|名称|航向/);
  });

  it("submits parsed values once required fields are filled", () => {
    const onSubmit = vi.fn();
    render(
      <WaypointForm mode="create" errorMessage={null} onSubmit={onSubmit} onCancel={() => {}} />,
    );

    fireEvent.change(screen.getByLabelText("任务类型"), { target: { value: "PATROL_POINT" } });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "gate-1" } });
    fireEvent.change(screen.getByLabelText("航向角(度)"), { target: { value: "90" } });
    fireEvent.click(screen.getByRole("button", { name: "确认创建" }));

    expect(onSubmit).toHaveBeenCalledWith({ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 90 });
  });

  it("does not clear user input when a server errorMessage is shown", () => {
    render(
      <WaypointForm
        mode="edit"
        initialValues={{ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 }}
        errorMessage="对象属性或几何不合法"
        onSubmit={() => {}}
        onCancel={() => {}}
      />,
    );

    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "changed-by-user" } });

    expect(screen.getByRole("alert")).toHaveTextContent("对象属性或几何不合法");
    expect(screen.getByLabelText("名称")).toHaveValue("changed-by-user");
  });

  it("edit mode shows a delete button that requires confirmation before calling onDelete", () => {
    const onDelete = vi.fn();
    render(
      <WaypointForm
        mode="edit"
        initialValues={{ taskType: "PATROL_POINT", label: "gate-1", headingDeg: 0 }}
        errorMessage={null}
        onSubmit={() => {}}
        onCancel={() => {}}
        onDelete={onDelete}
      />,
    );

    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    expect(onDelete).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    expect(onDelete).toHaveBeenCalled();
  });
});
