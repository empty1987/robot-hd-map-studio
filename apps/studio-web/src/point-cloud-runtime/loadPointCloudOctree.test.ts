import { Box3 } from "three";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ChunkDescriptor } from "@hdmap/contracts";
import { loadPointCloudOctree } from "./loadPointCloudOctree.js";
import * as buildModule from "./buildPointCloudOctree.js";
import { useLoadingStatsStore } from "./loadingStatsStore.js";

function chunk(
  id: string,
  box: [number, number, number, number, number, number],
): ChunkDescriptor {
  return { chunkId: id, lod: 0, boundingBox: box, pointCount: 1, uri: `http://x/${id}.bin` };
}

describe("loadPointCloudOctree", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    useLoadingStatsStore.getState().reset();
  });

  it("builds a point cloud octree from all successfully loaded chunks", async () => {
    const positions = new Float32Array([1, 1, 1]);
    // 每次调用 fetch 都构造新的 Response,避免多个 chunk 共享同一个已消费的 body stream。
    vi.stubGlobal(
      "fetch",
      vi.fn().mockImplementation(() =>
        Promise.resolve(new Response(positions.buffer, { status: 200 })),
      ),
    );
    const buildSpy = vi
      .spyOn(buildModule, "buildPointCloudOctree")
      .mockReturnValue({} as ReturnType<typeof buildModule.buildPointCloudOctree>);

    await loadPointCloudOctree({
      chunks: [chunk("a", [0, 0, 0, 1, 1, 1]), chunk("b", [1, 1, 1, 2, 2, 2])],
    });

    expect(buildSpy).toHaveBeenCalledTimes(1);
    const [rootBoundingBox, leaves] = buildSpy.mock.calls[0]!;
    expect(rootBoundingBox).toBeInstanceOf(Box3);
    expect(leaves).toHaveLength(2);
  });

  it("skips chunks that fail to load and still builds from the remaining ones", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        if (url.includes("bad")) {
          throw new Error("network error");
        }
        return new Response(new Float32Array([2, 2, 2]).buffer, { status: 200 });
      }),
    );
    const buildSpy = vi
      .spyOn(buildModule, "buildPointCloudOctree")
      .mockReturnValue({} as ReturnType<typeof buildModule.buildPointCloudOctree>);

    const promise = loadPointCloudOctree({
      chunks: [chunk("good", [0, 0, 0, 1, 1, 1]), chunk("bad", [1, 1, 1, 2, 2, 2])],
    });
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await promise;

    const [, leaves] = buildSpy.mock.calls[0]!;
    expect(leaves).toHaveLength(1);
    expect(leaves[0]?.id).toBe("good");
  });

  it("throws when every chunk fails to load", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("down")));

    const promise = loadPointCloudOctree({ chunks: [chunk("a", [0, 0, 0, 1, 1, 1])] });
    const expectation = expect(promise).rejects.toThrow(/全部 chunk 加载失败/);
    await vi.advanceTimersByTimeAsync(500 + 1000 + 2000);
    await expectation;
  });
});
