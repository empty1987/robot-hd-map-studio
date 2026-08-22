import { useToolStore } from "./toolStore.js";

/** 编辑工具栏:选择 / 创建任务点 / 创建通道 / 创建停靠点 / 创建设施线 / 创建区域(子阶段 B 后续切片在这里追加其它工具)。 */
export function ToolBar() {
  const mode = useToolStore((state) => state.mode);
  const setMode = useToolStore((state) => state.setMode);
  const pickError = useToolStore((state) => state.pickError);

  return (
    <div data-testid="tool-bar">
      <button type="button" aria-pressed={mode === "select"} onClick={() => setMode("select")}>
        选择
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-waypoint"}
        onClick={() => setMode("create-waypoint")}
      >
        创建任务点
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-channel"}
        onClick={() => setMode("create-channel")}
      >
        创建通道
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-dock"}
        onClick={() => setMode("create-dock")}
      >
        创建停靠点
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-facility"}
        onClick={() => setMode("create-facility")}
      >
        创建设施线
      </button>
      <button
        type="button"
        aria-pressed={mode === "create-zone"}
        onClick={() => setMode("create-zone")}
      >
        创建区域
      </button>
      {pickError ? <div role="alert">{pickError}</div> : null}
    </div>
  );
}
