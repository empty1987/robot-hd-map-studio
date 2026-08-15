import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { SemanticFeature } from "@hdmap/contracts";
import { FeatureInspectorPanel } from "./FeatureInspectorPanel.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { initialRevisionState } from "../revision-store/revisionReducers.js";

function resetStores() {
  act(() => {
    useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    useRevisionStore.setState({ ...initialRevisionState, revisionId: "rev-1", version: 0 });
  });
}

describe("FeatureInspectorPanel", () => {
  afterEach(() => {
    cleanup();
    resetStores();
  });

  it("renders nothing when there is no draft and no selection", () => {
    resetStores();
    render(<FeatureInspectorPanel />);
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();
  });

  it("renders a create form for a pending draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("waypoint-form")).toBeInTheDocument();

    act(() => {
      screen.getByLabelText("任务类型").dispatchEvent(new Event("focus"));
    });
    (screen.getByLabelText("任务类型") as HTMLSelectElement).value = "PATROL_POINT";
    (screen.getByLabelText("名称") as HTMLInputElement).value = "gate-1";
    screen.getByLabelText("任务类型").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByLabelText("名称").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(pending[0]?.operation.type).toBe("CREATE_FEATURE");
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("renders an edit form pre-filled from the selected WAYPOINT feature", () => {
    resetStores();
    const feature = {
      id: "f2",
      revisionId: "rev-1",
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "existing", headingDeg: 45 },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("f2");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByLabelText("名称")).toHaveValue("existing");
  });

  // 回归测试(问题 2):切换选中对象时不能复用上一个对象残留在表单里的值——
  // WaypointForm 内部用 useState/defaultValue 只在挂载时读取 initialValues,
  // 如果 FeatureInspectorPanel 渲染 WaypointForm 时不带 key,React 会在选中对象
  // 从 A 变成 B 时复用同一个组件实例,表单继续显示 A 的旧值。
  it("resets the form to the newly selected feature's values when switching selection without deselecting", () => {
    resetStores();
    const featureA = {
      id: "f-a",
      revisionId: "rev-1",
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [1, 2, 0] },
      properties: { taskType: "PATROL_POINT", label: "feature-a", headingDeg: 10 },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    const featureB = {
      id: "f-b",
      revisionId: "rev-1",
      featureType: "WAYPOINT",
      geometry: { type: "Point", coordinates: [3, 4, 0] },
      properties: { taskType: "PHOTO_POINT", label: "feature-b", headingDeg: 20 },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [featureA, featureB] });
      useToolStore.getState().selectFeature("f-a");
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByLabelText("名称")).toHaveValue("feature-a");

    // 不经过取消选中,直接切换选中另一个 WAYPOINT。
    act(() => {
      useToolStore.getState().selectFeature("f-b");
    });

    expect(screen.getByLabelText("名称")).toHaveValue("feature-b");
  });
});
