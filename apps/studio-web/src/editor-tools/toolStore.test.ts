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

  it("returns null when there is 1 accumulated point (0 after dropping the dblclick dup)", () => {
    expect(finalizeChannelDraftPoints([{ x: 0, y: 0, z: 0 }])).toBeNull();
  });

  it("returns null when there are 2 accumulated points (1 after dropping the dblclick dup)", () => {
    expect(
      finalizeChannelDraftPoints([
        { x: 0, y: 0, z: 0 },
        { x: 1, y: 1, z: 0 },
      ]),
    ).toBeNull();
  });

  it("drops the last point and returns the rest when there are 3 accumulated points", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    const p2 = { x: 1, y: 1, z: 0 };
    const p3 = { x: 1.01, y: 1.01, z: 0 };
    expect(finalizeChannelDraftPoints([p1, p2, p3])).toEqual([p1, p2]);
  });

  it("preserves point order for longer polylines", () => {
    const p1 = { x: 0, y: 0, z: 0 };
    const p2 = { x: 1, y: 0, z: 0 };
    const p3 = { x: 2, y: 0, z: 0 };
    const p4 = { x: 2.01, y: 0, z: 0 };
    expect(finalizeChannelDraftPoints([p1, p2, p3, p4])).toEqual([p1, p2, p3]);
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

  it("finishChannelDraft with enough points produces a CHANNEL draft and clears channelDraftPoints", () => {
    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1.01, y: 1.01, z: 0 });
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

  it("finishChannelDraft with too few points sets a pick error and produces no draft", () => {
    act(() => {
      useToolStore.getState().addChannelDraftPoint({ x: 0, y: 0, z: 0 });
      useToolStore.getState().addChannelDraftPoint({ x: 1, y: 1, z: 0 });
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
    it("多点累计 + 双击去重后产生 draft", () => {
      const { result } = renderHook(() => useToolStore());
      act(() => result.current.setMode("create-facility"));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.addFacilityDraftPoint({ x: 4, y: 5, z: 6 }));
      // 模拟双击:第二次 click 已追加点,finishFacilityDraft 去掉最后一个双击重复点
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

    it("finishFacilityDraft 点数不足时清空并提示", () => {
      const { result } = renderHook(() => useToolStore());
      act(() => result.current.setMode("create-facility"));
      act(() => result.current.addFacilityDraftPoint({ x: 1, y: 2, z: 3 }));
      act(() => result.current.addFacilityDraftPoint({ x: 4, y: 5, z: 6 }));
      // 只有 2 个点,双击去掉 1 个后剩 1 个 < 2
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
    it("create-zone 多点累计 + 双击去重闭合后产生 ZONE draft", () => {
      act(() => {
        useToolStore.getState().setMode("create-zone");
        useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
        // 第 4 个点模拟浏览器 dblclick 事件之前派发的第 2 次 click(末点重复),
        // finalizeZoneDraftPoints 的 slice(0,-1) 依赖此重复点存在才正确去重。
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 3, z: 0 });
      });
      expect(useToolStore.getState().zoneDraftPoints).toHaveLength(4);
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

    it("create-zone 点数不足清空并提示", () => {
      act(() => {
        useToolStore.getState().setMode("create-zone");
        useToolStore.getState().addZoneDraftPoint({ x: 0, y: 0, z: 0 });
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        // 末点重复模拟 dblclick 前的第二次 click(真实流程:2 顶点 + 双击)
        useToolStore.getState().addZoneDraftPoint({ x: 3, y: 0, z: 0 });
        useToolStore.getState().finishZoneDraft("z-1");
      });
      // finalize:[p1,p2,p2]→slice(0,-1)→[p1,p2]→闭合→[p1,p2,p1]=3<4→null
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
