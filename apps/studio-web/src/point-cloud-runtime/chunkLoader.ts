import type { ChunkDescriptor } from "@hdmap/contracts";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

const MAX_ATTEMPTS = 4;
const BASE_DELAY_MS = 500;

/** 单个 chunk 重试延迟:500ms → 1s → 2s(指数退避)。 */
export function chunkRetryDelay(attemptIndex: number): number {
  return BASE_DELAY_MS * 2 ** attemptIndex;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * 拉取单个 chunk 的二进制点位数据(预签名 URL 返回 application/octet-stream,
 * 按 M0-3 约定为 x,y,z 交错排列的 Float32Array)。失败按指数退避重试,最多
 * MAX_ATTEMPTS 次;全部失败后抛出错误——调用方(Task 7 的编排逻辑)负责决定
 * "跳过这个 chunk、继续渲染其余部分",而不是让整个视图崩溃或静默丢弃数据。
 */
export async function loadChunk(
  chunk: Pick<ChunkDescriptor, "chunkId" | "uri">,
  fetchImpl: typeof fetch = fetch,
): Promise<Float32Array> {
  const setStatus = useLoadingStatsStore.getState().setChunkStatus;
  setStatus(chunk.chunkId, "loading");

  let lastError: unknown;
  for (let attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
    try {
      const response = await fetchImpl(chunk.uri);
      if (!response.ok) {
        throw new Error(`chunk ${chunk.chunkId} 请求失败:HTTP ${response.status}`);
      }
      const buffer = await response.arrayBuffer();
      setStatus(chunk.chunkId, "loaded");
      return new Float32Array(buffer);
    } catch (error) {
      lastError = error;
      if (attempt < MAX_ATTEMPTS - 1) {
        await sleep(chunkRetryDelay(attempt));
      }
    }
  }

  setStatus(chunk.chunkId, "failed");
  throw lastError instanceof Error ? lastError : new Error(`chunk ${chunk.chunkId} 加载失败`);
}
