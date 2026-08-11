import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { chunkRetryDelay, loadChunk } from "./chunkLoader.js";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

describe("chunkRetryDelay", () => {
  it("doubles each attempt starting from 500ms", () => {
    expect(chunkRetryDelay(0)).toBe(500);
    expect(chunkRetryDelay(1)).toBe(1000);
    expect(chunkRetryDelay(2)).toBe(2000);
  });
});

describe("loadChunk", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    useLoadingStatsStore.getState().reset();
  });

  it("returns parsed Float32Array and marks chunk as loaded on success", async () => {
    const positions = new Float32Array([1, 2, 3, 4, 5, 6]);
    const fetchImpl = vi.fn().mockResolvedValue(new Response(positions.buffer, { status: 200 }));

    const result = await loadChunk({ chunkId: "c1", uri: "http://x/c1.bin" }, fetchImpl);

    expect(Array.from(result)).toEqual([1, 2, 3, 4, 5, 6]);
    expect(useLoadingStatsStore.getState().chunkStatus["c1"]).toBe("loaded");
  });

  it("retries on failure and eventually succeeds", async () => {
    const positions = new Float32Array([9, 9, 9]);
    const fetchImpl = vi
      .fn()
      .mockRejectedValueOnce(new Error("network blip"))
      .mockResolvedValueOnce(new Response(positions.buffer, { status: 200 }));

    const promise = loadChunk({ chunkId: "c2", uri: "http://x/c2.bin" }, fetchImpl);
    await vi.advanceTimersByTimeAsync(500);
    const result = await promise;

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    expect(Array.from(result)).toEqual([9, 9, 9]);
  });

  it("marks chunk as failed and throws after exhausting retries", async () => {
    const fetchImpl = vi.fn().mockRejectedValue(new Error("persistent failure"));

    const promise = loadChunk({ chunkId: "c3", uri: "http://x/c3.bin" }, fetchImpl);
    const expectation = expect(promise).rejects.toThrow("persistent failure");
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await expectation;
    expect(useLoadingStatsStore.getState().chunkStatus["c3"]).toBe("failed");
  });
});
