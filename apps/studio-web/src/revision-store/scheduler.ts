export interface Scheduler {
  schedule(fn: () => void, delayMs: number): void;
  cancel(): void;
}

/**
 * 基于 setTimeout 的可重置定时器:再次 schedule() 会取消前一次未触发的调用
 * (debounce 语义),用于"5 秒自动保存节流(队列有新增操作时重新计时)"与
 * "失败后的退避重试调度"。编辑锁心跳续期用同一个原语实现"重复"效果:
 * 每次续期成功/失败后由调用方自己再 schedule 一次,不用 setInterval——这样
 * 冲突/丢锁时可以立即停止,不必等待下一个 interval tick。
 */
export function createScheduler(): Scheduler {
  let handle: ReturnType<typeof setTimeout> | null = null;
  return {
    schedule(fn, delayMs) {
      if (handle !== null) {
        clearTimeout(handle);
      }
      handle = setTimeout(fn, delayMs);
    },
    cancel() {
      if (handle !== null) {
        clearTimeout(handle);
        handle = null;
      }
    },
  };
}

export const SAVE_THROTTLE_MS = 5000;
export const LOCK_HEARTBEAT_INTERVAL_MS = 15_000;
/** 锁冲突(lockState="conflict")时后台轮询重新取锁的间隔,与心跳续期同一量级。 */
export const LOCK_CONFLICT_RETRY_INTERVAL_MS = 5000;

const MAX_NETWORK_RETRY_DELAY_MS = 30_000;

/** 网络错误重试延迟:1s → 2s → 4s → ... 最多 30s,与 chunkLoader/useManifest 已有的退避风格一致。 */
export function networkRetryDelay(attemptIndex: number): number {
  return Math.min(1000 * 2 ** attemptIndex, MAX_NETWORK_RETRY_DELAY_MS);
}
