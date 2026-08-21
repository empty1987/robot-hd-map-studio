import { PointCloudOctree, Potree, V2_LOADER as loadOctree } from "@pnext/three-loader";
import type { PointCloudManifest } from "@hdmap/contracts";

type PotreeAssetLocation = PointCloudManifest["potree"];

/**
 * 把 `loading2` 加载器内部拼出的相对路径请求(`basePath + 文件名`,不带查询串,
 * 不是我们签发的真正预签名 URL)映射到 manifest 里对应的短时预签名 URL。
 *
 * 实测确认(读取 pnext/three-loader 官方源码 `loading2/octree-loader.ts`):
 * `OctreeLoader` 构造时用 `extractBasePath(metadataUri)` 算出 `basePath`,再拼出
 * `hierarchyPath = basePath + "hierarchy.bin"`/`octreePath = basePath + "octree.bin"`,
 * `NodeLoader.loadHierarchy()` 调用 `getUrl(this.hierarchyPath)` 时传入的就是这个
 * 拼接结果——不是我们预签名时用的原始 URL(带 `X-Amz-Signature` 等查询参数),
 * 所以这里必须按"文件名结尾"匹配,不能用精确字符串比较。
 * `metadata.json` 不走这个钩子:`OctreeLoader.load(url)` 里的 `fetchMetadata` 直接
 * `xhrRequest(url)` 请求传入 `.load()`/`V2_LOADER()` 的那个 URL 本身。
 */
export function buildGetUrl(potree: PotreeAssetLocation): (url: string) => string {
  return (url: string): string => {
    if (url.endsWith("octree.bin")) {
      return potree.octreeUri;
    }
    if (url.endsWith("hierarchy.bin")) {
      return potree.hierarchyUri;
    }
    return url;
  };
}

/** 直接透传给 fetch;不缓存、不重写请求头,Range 请求头由库自己按需附加。 */
function xhrRequest(input: RequestInfo, init?: RequestInit): Promise<Response> {
  return fetch(input, init);
}

export interface StreamingOctreeResult {
  pco: PointCloudOctree;
  /** intensity 属性的真实 [min, max];metadata.json 里没有该属性时为 undefined。 */
  intensityRange: [number, number] | undefined;
}

/**
 * 用 `@pnext/three-loader` 的 `loading2` 原生流式加载器把 `PointCloudManifest.potree`
 * 转成可挂场景的 `PointCloudOctree`。取代旧的"并发拉取全部 chunk 二进制、内存里
 * 手搭单层八叉树"实现(`buildPointCloudOctree.ts`/`octreeAdapter.ts`/`chunkLoader.ts`,
 * 已删除)——真正的多级 LOD 由 PotreeConverter 在转换阶段产出,浏览器只按相机距离/
 * 屏幕误差动态加载/卸载节点,不需要一次性下载全部点。
 *
 * intensityRange 必须在这里(而不是调用方)读取:`loadOctree` 返回值的静态类型是
 * `loading2` 自己的 `OctreeGeometry`,`pointAttributes.getAttribute()` 类型完整;
 * 一旦塞进 `PointCloudOctree.pcoGeometry`(类型是 `PointCloudOctreeGeometry | OctreeGeometry`
 * 的联合),`pointAttributes` 就被拓宽成两个同名但结构不同的 `PointAttributes` 类型的
 * 联合(旧 `loading` 版本没有 `getAttribute` 方法),调用方那一层再读就会类型报错。
 */
export async function loadStreamingOctree(
  potree: Potree,
  manifest: Pick<PointCloudManifest, "potree">,
): Promise<StreamingOctreeResult> {
  const getUrl = buildGetUrl(manifest.potree);
  const geometry = await loadOctree(manifest.potree.metadataUri, getUrl, xhrRequest);
  const intensityAttribute = geometry.pointAttributes?.getAttribute("intensity");
  const intensityRange = intensityAttribute?.range as [number, number] | undefined;
  return { pco: new PointCloudOctree(potree, geometry), intensityRange };
}
