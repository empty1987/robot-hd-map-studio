import { describe, expect, it } from "vitest";
import { useCameraCommandStore } from "./useCameraCommandStore.js";

describe("useCameraCommandStore", () => {
  it("初始 focusTarget 为 null", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    expect(useCameraCommandStore.getState().focusTarget).toBeNull();
  });

  it("focusOn 写入 anchor + featureId 到 focusTarget", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    useCameraCommandStore.getState().focusOn({ x: 5, y: 6, z: 7 }, "feature-1");

    const target = useCameraCommandStore.getState().focusTarget;
    expect(target).toEqual({
      anchor: { x: 5, y: 6, z: 7 },
      featureId: "feature-1",
    });
  });

  it("focusOn 接受 null featureId(跨对象问题只飞 anchor 不高亮)", () => {
    useCameraCommandStore.setState({ focusTarget: null });
    useCameraCommandStore.getState().focusOn({ x: 1, y: 2, z: 3 }, null);

    expect(useCameraCommandStore.getState().focusTarget).toEqual({
      anchor: { x: 1, y: 2, z: 3 },
      featureId: null,
    });
  });

  it("clear 清空 focusTarget(消费命令)", () => {
    useCameraCommandStore.getState().focusOn({ x: 1, y: 2, z: 3 }, "f1");
    useCameraCommandStore.getState().clear();

    expect(useCameraCommandStore.getState().focusTarget).toBeNull();
  });
});
