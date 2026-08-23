import type { LockState, SaveStatus } from "./revisionReducers.js";

/** 顶部会话栏的编辑锁状态文案；session-shell 不需要知道 LockState 的具体取值。 */
export function describeLockStatus(
  lockState: LockState,
  expiresAt: string | null,
  nowMs: number,
): string {
  switch (lockState) {
    case "idle":
    case "acquiring":
      return "正在获取编辑锁…";
    case "held": {
      if (!expiresAt) {
        return "编辑锁:持有中";
      }
      const remainingSec = Math.max(
        0,
        Math.round((new Date(expiresAt).getTime() - nowMs) / 1000),
      );
      return `编辑锁:持有中(剩余 ${remainingSec}s)`;
    }
    case "conflict":
      return "编辑锁被占用,当前为只读模式(正在自动等待锁释放…)";
    case "lost":
      return "编辑锁已丢失,后续修改未保存";
    default:
      return "";
  }
}

export function describeSaveStatus(saveStatus: SaveStatus): string {
  switch (saveStatus) {
    case "idle":
      return "";
    case "saving":
      return "保存中…";
    case "saved":
      return "已保存";
    case "retrying":
      return "网络中断,待重试";
    case "error":
      return "保存失败,请检查表单";
    default:
      return "";
  }
}
