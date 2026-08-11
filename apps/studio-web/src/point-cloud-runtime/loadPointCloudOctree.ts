import type { Box3 } from "three";
import type { ChunkManifest } from "@hdmap/contracts";
import type { PointCloudOctree } from "@pnext/three-loader";
import { buildPointCloudOctree } from "./buildPointCloudOctree.js";
import { loadChunk } from "./chunkLoader.js";
import { planOctree } from "./octreeAdapter.js";

interface LoadedLeaf {
  id: string;
  boundingBox: Box3;
  positions: Float32Array;
}

/**
 * 编排:manifest → 并发拉取全部 chunk 二进制 → 内存构建 PointCloudOctree。
 * 单个 chunk 拉取失败(重试耗尽后)不会让整体失败——跳过该 chunk,继续用其余
 * chunk 构建点云;失败状态已经在 loadChunk 里写入 loadingStatsStore 供状态条
 * 展示"部分区块加载失败"。若全部 chunk 都失败则抛出错误(没有任何数据可渲染),
 * 不静默展示一个空场景。
 */
export async function loadPointCloudOctree(
  manifest: Pick<ChunkManifest, "chunks">,
): Promise<PointCloudOctree> {
  const plan = planOctree(manifest);

  const settled = await Promise.allSettled(
    plan.leaves.map(
      async (leaf): Promise<LoadedLeaf> => ({
        id: leaf.id,
        boundingBox: leaf.boundingBox,
        positions: await loadChunk(leaf.chunk),
      }),
    ),
  );

  const succeeded = settled
    .filter(
      (result): result is PromiseFulfilledResult<LoadedLeaf> => result.status === "fulfilled",
    )
    .map((result) => result.value);

  if (succeeded.length === 0) {
    throw new Error("loadPointCloudOctree: 全部 chunk 加载失败,无数据可渲染");
  }

  return buildPointCloudOctree(
    plan.rootBoundingBox,
    succeeded.map((leaf) => ({
      id: leaf.id,
      boundingBox: leaf.boundingBox,
      positions: leaf.positions,
    })),
  );
}
