import { spawn } from "node:child_process";
import { join } from "node:path";

export type SamplingMethod = "poisson" | "poisson_average" | "random";

/**
 * PotreeConverter 可执行文件的绝对路径(与 Dockerfile 里 `COPY ... /usr/local/bin/PotreeConverter`
 * 保持一致)。实测确认(2026-08-19,真实容器 + 真实点云):PotreeConverter 启动时会用
 * `argv[0]` 反解自身安装目录(疑似用于定位内嵌 viewer 资源),如果用裸命令名让 PATH
 * 解析(`spawn("PotreeConverter", ...)`),`argv[0]` 传入的是字面字符串 "PotreeConverter"
 * 而非绝对路径,会在当前工作目录下找不到同名文件,抛出
 * `std::filesystem::filesystem_error: cannot make canonical path` 并 core dump——
 * 不区分是否带 `--help`,任何调用方式都会崩溃。必须显式传绝对路径规避。
 */
const POTREE_CONVERTER_BIN = "/usr/local/bin/PotreeConverter";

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
    const child = spawn(POTREE_CONVERTER_BIN, [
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
