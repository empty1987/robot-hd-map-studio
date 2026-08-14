import { act } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { useToolStore } from "./toolStore.js";

describe("useToolStore", () => {
  afterEach(() => {
    act(() => {
      useToolStore.setState({ mode: "select", selectedFeatureId: null, draft: null, pickError: null });
    });
  });

  it("defaults to select mode with nothing selected or drafted", () => {
    const state = useToolStore.getState();
    expect(state.mode).toBe("select");
    expect(state.selectedFeatureId).toBeNull();
    expect(state.draft).toBeNull();
  });

  it("setMode switches mode and clears selection/draft/pickError", () => {
    act(() => {
      useToolStore.getState().selectFeature("f1");
      useToolStore.getState().setMode("create-waypoint");
    });
    expect(useToolStore.getState().mode).toBe("create-waypoint");
    expect(useToolStore.getState().selectedFeatureId).toBeNull();
  });

  it("startDraft stores the draft and clears any pick error", () => {
    act(() => {
      useToolStore.getState().setPickError("上一次失败");
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
    });
    expect(useToolStore.getState().draft).toEqual({
      featureId: "f1",
      position: { x: 1, y: 2, z: 0 },
    });
    expect(useToolStore.getState().pickError).toBeNull();
  });

  it("clearDraft removes the draft", () => {
    act(() => {
      useToolStore.getState().startDraft({ featureId: "f1", position: { x: 1, y: 2, z: 0 } });
      useToolStore.getState().clearDraft();
    });
    expect(useToolStore.getState().draft).toBeNull();
  });

  it("selectFeature sets selectedFeatureId (or clears it with null)", () => {
    act(() => {
      useToolStore.getState().selectFeature("f2");
    });
    expect(useToolStore.getState().selectedFeatureId).toBe("f2");

    act(() => {
      useToolStore.getState().selectFeature(null);
    });
    expect(useToolStore.getState().selectedFeatureId).toBeNull();
  });
});
