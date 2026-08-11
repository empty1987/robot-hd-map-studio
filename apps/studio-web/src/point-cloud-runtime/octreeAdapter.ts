import { Box3, Vector3 } from "three";
import type { ChunkDescriptor, ChunkManifest } from "@hdmap/contracts";

export interface OctreeLeafPlan {
  id: string;
  boundingBox: Box3;
  chunk: ChunkDescriptor;
}

export interface OctreePlan {
  rootBoundingBox: Box3;
  leaves: OctreeLeafPlan[];
}

/**
 * 纯函数:把 ChunkManifest 的扁平 chunk 列表转换成"单层八叉树构建计划"
 * (root 包围盒 = 所有 chunk 包围盒的并集)。不触碰网络、不触碰 Three.js/Potree
 * 渲染对象,只做几何计算,方便独立单测。
 */
export function planOctree(manifest: Pick<ChunkManifest, "chunks">): OctreePlan {
  if (manifest.chunks.length === 0) {
    throw new Error("planOctree: manifest 不含任何 chunk");
  }

  const leaves: OctreeLeafPlan[] = manifest.chunks.map((chunk) => ({
    id: chunk.chunkId,
    boundingBox: boundingBoxFromDescriptor(chunk),
    chunk,
  }));

  const rootBoundingBox = leaves[0]!.boundingBox.clone();
  for (const leaf of leaves.slice(1)) {
    rootBoundingBox.union(leaf.boundingBox);
  }

  return { rootBoundingBox, leaves };
}

function boundingBoxFromDescriptor(chunk: ChunkDescriptor): Box3 {
  const [minX, minY, minZ, maxX, maxY, maxZ] = chunk.boundingBox;
  return new Box3(new Vector3(minX, minY, minZ), new Vector3(maxX, maxY, maxZ));
}
