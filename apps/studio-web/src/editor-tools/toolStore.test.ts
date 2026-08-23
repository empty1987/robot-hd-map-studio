import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { finalizeChannelDraftPoints, useToolStore } from "./toolStore.js";

function resetStore() {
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
  });
}

describe("finalizeChannelDraftPoints", () => {
  it("returns null when there are 0 accumulated points", () => {
    expect(finalizeChannelDraftPoints([])).toBeNull();
  });

  it("returns null when a lone dblclick only accumulates one repeated point (real browser: dblclick alone fires 2 click events at the same coordinate)", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    expect(finalizeChannelDraftPoints([p1, p1])).toBeNull();
  });

  it("drops all trailing duplicates from a real two-point draw (click(p1) click(p2) dblclick(p2) fires 4 click events: p1, p2, p2, p2)", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    const p2 = { x: 1, y: 1, z: 0 };
    expect(finalizeChannelDraftPoints([p1, p2, p2, p2])).toEqual([p1, p2]);
  });

  it("preserves point order for longer polylines and still strips all trailing duplicates (click(p1) click(p2) click(p3) dblclick(p3))", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    const p2 = { x: 1, y: 0, z: 0 };
    const p3 = { x: 2, y: 0, z: 0 };
    expect(finalizeChannelDraftPoints([p1, p2, p3, p3, p3])).toEqual([p1, p2, p3]);
  });

  it("only strips trailing duplicates, not an earlier point that happens to share coordinates with the end", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    const p2 = { x: 1, y: 0, z: 0 };
    // p1 与末尾坐标相同,但不相邻——不应被误剥离,折线首尾重合是合法几何(闭环通道)。
    expect(finalizeChannelDraftPoints([p1, p2, p1, p1])).toEqual([p1, p2, p1]);
  });
});

describe("useToolStore", () => {
  afterEach(() => {
    resetStore();
  });

  it("defaults to select mode with nothing selected, drafted, or drawn", () => {
    const state = useToolStore.getState();
    expect(state.mode).toBe("select");
    expect(state.selectedFeatureId).toBeNull();
    expect(state.draft).toBeNull();
    expect(state.channelDraftPoints).toBeNull();
  });

  it("setMode switches mode and clears selection/draft/pickError/channelDraftPoints", () => {
    act(() => {
      useToolStore.getState().selectFeature("f1");
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().setMode("create-waypoint");
    });
    const state = useToolStore.getState();
    expect(state.mode).toBe("create-waypoint");
    expect(state.selectedFeatureId).toBeNull();
    expect(state.channelDraftPoints).toBeNull();
  });

  it("startWaypointDraft stores a WAYPOINT draft and clears any pick error", () => {
    act(() => {
      useToolStore.getState().setPickError("上一次失败");
      useToolStore.getState().startWaypointDraft("f1", { x: 1, y: 2, z: 0 });
    });
    expect(useToolStore.getState().draft).toEqual({
      featureType: "WAYPOINT",
      featureId: "f1",
      position: { x: 1, y: 2, z: 0 },
    });
    expect(useToolStore.getState().pickError).toBeNull();
  });

  it("startDockDraft stores a DOCK draft and clears any pick error", () => {
    act(() => {
      useToolStore.getState().setPickError("上一次失败");
      useToolStore.getState().startDockDraft("d1", { x: 3, y: 4, z: 0 });
    });
    expect(useToolStore.getState().draft).toEqual({
      featureType: "DOCK",
      featureId: "d1",
      position: { x: 3, y: 4, z: 0 },
    });
    expect(useToolStore.getState().pickError).toBeNull();
  });

  it("clearDraft removes the draft", () => {
    act(() => {
      useToolStore.getState().startWaypointDraft("f1", { x: 1, y: 2, z: 0 });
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

  it("addChannelDraftPoint accumulates points in order and clears pickError", () => {
    act(() => {
      useToolStore.getState().setPickError("上一次失败");
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
    });
    expect(useToolStore.getState().channelDraftPoints).toEqual([{ x: 0, y: 0, z: 0 }]);
    expect(useToolStore.getState().pickError).toBeNull();

    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
    });
    expect(useToolStore.getState().channelDraftPoints).toEqual([
      { x: 0, y: 0, z: 0 },
      { x: 1, y: 1, z: 0 },
    ]);
  });

  it("finishChannelDraft with enough points produces a CHANNEL draft and clears channelDraftPoints (real click(p1) click(p2) dblclick(p2) sequence: dblclick alone fires 2 click events)", () => {
    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().finishChannelDraft("channel-1");
    });
    expect(useToolStore.getState().channelDraftPoints).toBeNull();
    expect(useToolStore.getState().draft).toEqual({
      featureType: "CHANNEL",
      featureId: "channel-1",
      points: [
        { x: 0, y: 0, z: 0 },
        { x: 1, y: 1, z: 0 },
      ],
    });
  });

  it("finishChannelDraft with too few points sets a pick error and produces no draft (real lone-dblclick sequence: 2 click events at the same point)", () => {
    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().finishChannelDraft("channel-1");
    });
    expect(useToolStore.getState().channelDraftPoints).toBeNull();
    expect(useToolStore.getState().draft).toBeNull();
    expect(useToolStore.getState().pickError).toBe("通道至少需要 2 个落点,已取消本次绘制");
  });

  it("finishChannelDraft does nothing when no drawing is in progress", () => {
    act(() => {
      useToolStore.getState().finishChannelDraft("channel-1");
    });
    expect(useToolStore.getState().draft).toBeNull();
    expect(useToolStore.getState().pickError).toBeNull();
  });

  it("cancelChannelDraft clears channelDraftPoints without touching draft", () => {
    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().cancelChannelDraft();
    });
    expect(useToolStore.getState().channelDraftPoints).toBeNull();
    expect(useToolStore.getState().draft).toBeNull();
  });

  describe("FACILITY 草稿", () => {
    it("多点累计 + 双击去重后产生 draft(真实事件流:click(p1) click(p2) dblclick(p2),dblclick 本身触发 2 次 click)", () => {
      const { result } = renderHook(() => useToolStore());
      act(() => result.current.setMode("create-facility"));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.addFacilityDraftPoint({ x: 4, y: 5, z: 6 }));
      act(() => result.current.addFacilityDraftPoint({ x: 4, y: 5, z: 6 }));
      act(() => result.current.addFacilityDraftPoint({ x: 4, y: 5, z: 6 }));
      act(() => result.current.finishFacilityDraft("f1"));
      expect(result.current.draft).toEqual({
        featureType: "FACILITY",
        featureId: "f1",
        points: [
          { x: 1, y: 2, z: 3 },
          { x: 4, y: 5, z: 6 },
        ],
      });
      expect(result.current.facilityDraftPoints).toBeNull();
    });

    it("finishFacilityDraft 点数不足时清空并提示(真实事件流:单独 dblclick 触发 2 次 click,剥离后剩 1 个点)", () => {
      const { result } = renderHook(() => useToolStore());
      act(() => result.current.setMode("create-facility"));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.finishFacilityDraft("f1"));
      expect(result.current.draft).toBeNull();
      expect(result.current.facilityDraftPoints).toBeNull();
      expect(result.current.pickError).toContain("2 个落点");
    });

    it("cancelFacilityDraft 清空绘制中状态", () => {
      const { result } = renderHook(() => useToolStore());
      act(() => result.current.setMode("create-facility"));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.cancelFacilityDraft());
      expect(result.current.facilityDraftPoints).toBeNull();
    });
  });

  describe("ZONE 草稿", () => {
    it("create-zone 多点累计 + 双击去重闭合后产生 ZONE draft(真实事件流:click(p1) click(p2) click(p3) dblclick(p3),dblclick 本身触发 2 次 click)", () => {
      act(() => {
        useToolStore.getState().setMode("create-zone");
        useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
      });
      expect(useToolStore.getState().zoneDraftPoints).toHaveLength(5);
      act(() => {
        useToolStore.getState().finishZoneDraft("z-1");
      });
      const draft = useToolStore.getState().draft;
      expect(draft).toEqual({
        featureType: "ZONE",
        featureId: "z-1",
        points: [
          { x: 0, y: 0, z: 0 },
          { x: 3, y: 0, z: 0 },
          { x: 3, y: 3, z: 0 },
          { x: 0, y: 0, z: 0 },
        ],
      });
      expect(useToolStore.getState().zoneDraftPoints).toBeNull();
    });

    it("create-zone 点数不足清空并提示(真实事件流:click(p1) click(p2) dblclick(p2),剥离后仅 2 个不同顶点)", () => {
      act(() => {
        useToolStore.getState().setMode("create-zone");
        useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().finishZoneDraft("z-1");
      });
      // finalize:[p1,p2,p2,p2]→剥离连续重复→[p1,p2]→闭合→[p1,p2,p1]=3<4→null
      expect(useToolStore.getState().draft).toBeNull();
      expect(useToolStore.getState().zoneDraftPoints).toBeNull();
      expect(useToolStore.getState().pickError).toContain("区域至少需要 3 个落点");
    });

    it("cancelZoneDraft 清空", () => {
      act(() => {
        useToolStore.getState().setMode("create-zone");
        useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
        useToolStore.getState().cancelZoneDraft();
      });
      expect(useToolStore.getState().zoneDraftPoints).toBeNull();
    });
  });
});
