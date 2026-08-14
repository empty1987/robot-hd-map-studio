import { useToolStore } from "./toolStore.js";

/** 编辑工具栏:选择 / 创建任务点(子阶段 A 仅 WAYPOINT,子阶段 B 在这里追加其它工具)。 */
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
      {pickError ? <div role="alert">{pickError}</div> : null}
    </div>
  );
}
