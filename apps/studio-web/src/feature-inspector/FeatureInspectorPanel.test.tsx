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
});
