import { spawn } from "node:child_process";
import { join } from "node:path";

export type SamplingMethod = "poisson" | "poisson_average" | "random";

export interface ConvertToOctreeOptions {
  inputLasPath: string;
  outputDir: string;
  /** 默认 "random"(转换速度优先);PotreeConverter 自身默认是 "poisson"(质量更好但慢)。 */
  samplingMethod?: SamplingMethod;
}

export interface OctreeConversionResult {
  metadataPath: string;
  octreePath: string;
  hierarchyPath: string;
}

/**
 * 调用官方 PotreeConverter 2.0(BSD-2-clause,编译进本服务的 Docker 镜像)把 LAS
 * 转成流式八叉树三件套。命令行参数确认自源码 `Converter/src/main.cpp` 的
 * `parseArguments`(`-i/--source`/`-o/--outdir`/`-m/--method`),不是从 README 猜的。
 * 产物固定是 `outputDir` 下的 `metadata.json`/`octree.bin`/`hierarchy.bin` 三个文件,
 * 与 `@pnext/three-loader` 的 `loading2/octree-loader.ts` 里 `HIERARCHY_FILE`/
 * `OCTREE_FILE` 常量(不带子目录前缀)完全对应。
 */
export function convertToOctree(options: ConvertToOctreeOptions): Promise<OctreeConversionResult> {
  const samplingMethod = options.samplingMethod ?? "random";

  return new Promise((resolve, reject) => {
    const child = spawn("PotreeConverter", [
      options.inputLasPath,
      "-o",
      options.outputDir,
      "-m",
      samplingMethod,
    ], {});

    let stderr = "";
    child.stderr.on("data", (chunk: Buffer) => {
      stderr += chunk.toString("utf-8");
    });

    child.on("error", (error) => {
      reject(error);
    });

    child.on("close", (code) => {
      if (code === 0) {
        resolve({
          metadataPath: join(options.outputDir, "metadata.json"),
          octreePath: join(options.outputDir, "octree.bin"),
          hierarchyPath: join(options.outputDir, "hierarchy.bin"),
        });
        return;
      }
      reject(new Error(`PotreeConverter 失败,退出码 ${code}: ${stderr}`));
    });
  });
}
