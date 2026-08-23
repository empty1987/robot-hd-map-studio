import { describe, expect, it } from "vitest";
import { buildGetUrl } from "./loadStreamingOctree.js";

/**
 * buildGetUrl 是纯函数,直接单测覆盖三种文件名映射——这是 `loading2` 加载器
 * 内部拼接的相对路径(basePath + 文件名,不带查询串)到我们真正的短时预签名 URL
 * (带 X-Amz-Signature 等查询串)的映射逻辑,是本模块唯一需要单测覆盖的自有逻辑;
 * `V2_LOADER`/`PointCloudOctree` 是外部库,其正确性已通过真实容器+真实点云的
 * 人工验证覆盖(见 docs/adr/0001-lanelet2-mapping-vertical-slice.md)。
 */
describe("buildGetUrl", () => {
  const potree = {
    metadataUri: "https://minio.local/bucket/potree/metadata.json?X-Amz-Signature=meta",
    octreeUri: "https://minio.local/bucket/potree/octree.bin?X-Amz-Signature=octree",
    hierarchyUri: "https://minio.local/bucket/potree/hierarchy.bin?X-Amz-Signature=hierarchy",
  };

  it("maps a url ending in octree.bin to the presigned octreeUri", () => {
    const getUrl = buildGetUrl(potree);
    expect(getUrl("https://minio.local/bucket/potree/octree.bin")).toBe(potree.octreeUri);
  });

  it("maps a url ending in hierarchy.bin to the presigned hierarchyUri", () => {
    const getUrl = buildGetUrl(potree);
    expect(getUrl("https://minio.local/bucket/potree/hierarchy.bin")).toBe(potree.hierarchyUri);
  });

  it("matches by filename suffix, not exact string equality", () => {
    // loading2 内部拼出的 basePath 不带查询串,与我们的预签名 URL 字符串本身
    // 完全不同——必须按结尾匹配,精确匹配会永远命不中。
    const getUrl = buildGetUrl(potree);
    expect(getUrl("https://internal-base-path-not-a-real-signed-url/octree.bin")).toBe(
      potree.octreeUri,
    );
  });

  it("passes through unrecognized urls unchanged", () => {
    const getUrl = buildGetUrl(potree);
    expect(getUrl("https://minio.local/bucket/potree/colors.glbin")).toBe(
      "https://minio.local/bucket/potree/colors.glbin",
    );
  });
});
