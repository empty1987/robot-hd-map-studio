import { spawn } from "node:child_process";

export interface PcdToLasOptions {
  inputPcdPath: string;
  outputLasPath: string;
}

/**
 * 调用 PDAL CLI 把 ASCII PCD 转成 LAS——PotreeConverter 2.0 只吃 LAS/LAZ,不直接
 * 支持 PCD(已在设计规格里用官方文档核实过)。`pdal translate <input> <output>`
 * 靠文件扩展名自动推断 reader/writer(PDAL 官方文档明确说明),不需要显式指定
 * `--reader readers.pcd --writer writers.las`。
 */
export function pcdToLas(options: PcdToLasOptions): Promise<void> {
  return new Promise((resolve, reject) => {
    const child = spawn("pdal", ["translate", options.inputPcdPath, options.outputLasPath], {});

    let stderr = "";
    child.stderr.on("data", (chunk: Buffer) => {
      stderr += chunk.toString("utf-8");
    });

    child.on("error", (error) => {
      reject(error);
    });

    child.on("close", (code) => {
      if (code === 0) {
        resolve();
        return;
      }
      reject(new Error(`pdal translate 失败,退出码 ${code}: ${stderr}`));
    });
  });
}
