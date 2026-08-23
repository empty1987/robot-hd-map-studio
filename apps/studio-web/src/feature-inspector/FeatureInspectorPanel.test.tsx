import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { SemanticFeature } from "@hdmap/contracts";
import { FeatureInspectorPanel } from "./FeatureInspectorPanel.js";
import { useToolStore } from "../editor-tools/toolStore.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { initialRevisionState } from "../revision-store/revisionReducers.js";

function resetStores() {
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
    expect(screen.queryByTestId("channel-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("dock-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("facility-form")).not.toBeInTheDocument();
  });

  it("renders a create form for a pending WAYPOINT draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().startWaypointDraft("f1", { x: 1, y: 2, z: 0 });
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("waypoint-form")).toBeInTheDocument();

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

  it("renders a create form for a pending CHANNEL draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      // 真实事件流:click(p1) click(p2) dblclick(p2),dblclick 本身触发 2 次 click
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().finishChannelDraft("channel-1");
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("channel-form")).toBeInTheDocument();
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();

    (screen.getByLabelText("方向") as HTMLSelectElement).value = "FORWARD";
    screen.getByLabelText("方向").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(
      (pending[0]?.operation.payload as { featureType?: string }).featureType,
    ).toBe("CHANNEL");
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("renders a create form for a pending DOCK draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().startDockDraft("d1", { x: 3, y: 4, z: 0 });
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("dock-form")).toBeInTheDocument();
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("channel-form")).not.toBeInTheDocument();

    (screen.getByLabelText("类型") as HTMLSelectElement).value = "CHARGING";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(
      (pending[0]?.operation.payload as { featureType?: string }).featureType,
    ).toBe("DOCK");
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("renders a create form for a pending FACILITY draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().setMode("create-facility");
      // 真实事件流:click(p1) click(p2) dblclick(p2),dblclick 本身触发 2 次 click
      useToolStore.getState().addFacilityDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addFacilityDraftPoint({ x: 2, y: 3, z: 0 });
      useToolStore.getState().addFacilityDraftPoint({ x: 2, y: 3, z: 0 });
      useToolStore.getState().addFacilityDraftPoint({ x: 2, y: 3, z: 0 });
      useToolStore.getState().finishFacilityDraft("fac-1");
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("facility-form")).toBeInTheDocument();
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("channel-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("dock-form")).not.toBeInTheDocument();

    (screen.getByLabelText("类型") as HTMLSelectElement).value = "STOP_LINE";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(
      (pending[0]?.operation.payload as { featureType?: string }).featureType,
    ).toBe("FACILITY");
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("renders a create form for a pending ZONE draft and enqueues a CREATE_FEATURE on submit", () => {
    resetStores();
    act(() => {
      useToolStore.getState().setMode("create-zone");
      // 真实事件流:click(p1) click(p2) click(p3) dblclick(p3),dblclick 本身触发 2 次 click
      useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
      useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
      useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
      useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
      useToolStore.getState().finishZoneDraft("zone-1");
    });

    render(<FeatureInspectorPanel />);
    expect(screen.getByTestId("zone-form")).toBeInTheDocument();
    expect(screen.queryByTestId("waypoint-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("channel-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("dock-form")).not.toBeInTheDocument();
    expect(screen.queryByTestId("facility-form")).not.toBeInTheDocument();

    (screen.getByLabelText("类型") as HTMLSelectElement).value = "NO_GO_ZONE";
    screen.getByLabelText("类型").dispatchEvent(new Event("change", { bubbles: true }));
    screen.getByRole("button", { name: "确认创建" }).click();

    const pending = useRevisionStore.getState().pendingOperations;
    expect(pending).toHaveLength(1);
    expect(
      (pending[0]?.operation.payload as { featureType?: string }).featureType,
    ).toBe("ZONE");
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

  it("renders an edit form pre-filled from the selected CHANNEL feature", () => {
    resetStores();
    const feature = {
      id: "c1",
      revisionId: "rev-1",
      featureType: "CHANNEL",
      geometry: {
        type: "LineString",
        coordinates: [
          [1, 2, 0],
          [3, 4, 0],
        ],
      },
      properties: { direction: "FORWARD", widthMeters: 2.4, speedLimitKph: 8, enabled: true },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("c1");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByTestId("channel-form")).toBeInTheDocument();
    expect(screen.getByLabelText("宽度(米)")).toHaveValue(2.4);
  });

  it("renders an edit form pre-filled from the selected DOCK feature", () => {
    resetStores();
    const feature = {
      id: "d1",
      revisionId: "rev-1",
      featureType: "DOCK",
      geometry: { type: "Point", coordinates: [3, 4, 0.1] },
      properties: {
        dockType: "CHARGING",
        headingDeg: 180,
        clearanceMeters: 1.5,
        isLocalizationAnchor: true,
      },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("d1");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByTestId("dock-form")).toBeInTheDocument();
    expect(screen.getByLabelText("安全距离(米)")).toHaveValue(1.5);
    expect(screen.getByLabelText("定位锚点")).toBeChecked();
  });

  it("renders an edit form pre-filled from the selected FACILITY feature", () => {
    resetStores();
    const feature = {
      id: "fac-1",
      revisionId: "rev-1",
      featureType: "FACILITY",
      geometry: {
        type: "LineString",
        coordinates: [
          [0, 0, 0],
          [2, 3, 0],
        ],
      },
      properties: { facilityType: "SPEED_BUMP", riskLevel: "HIGH" },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("fac-1");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByTestId("facility-form")).toBeInTheDocument();
    expect(screen.getByLabelText("类型")).toHaveValue("SPEED_BUMP");
    expect(screen.getByLabelText("风险等级")).toHaveValue("HIGH");
  });

  it("renders an edit form pre-filled from the selected ZONE feature", () => {
    resetStores();
    const feature = {
      id: "zone-1",
      revisionId: "rev-1",
      featureType: "ZONE",
      geometry: {
        type: "Polygon",
        coordinates: [[[0, 0, 0], [3, 0, 0], [3, 3, 0], [0, 0, 0]]],
      },
      properties: { zoneType: "NO_GO_ZONE", enabled: true, speedLimitKph: 15 },
      createdAt: "x",
      updatedAt: "x",
    } as SemanticFeature;
    act(() => {
      useRevisionStore.setState({ features: [feature] });
      useToolStore.getState().selectFeature("zone-1");
    });

    render(<FeatureInspectorPanel />);

    expect(screen.getByTestId("zone-form")).toBeInTheDocument();
    expect(screen.getByLabelText("类型")).toHaveValue("NO_GO_ZONE");
  });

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

    act(() => {
      useToolStore.getState().selectFeature("f-b");
    });

    expect(screen.getByLabelText("名称")).toHaveValue("feature-b");
  });
});
