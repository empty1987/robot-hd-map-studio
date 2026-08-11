import { execFileSync } from "node:child_process";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

interface ComposePsEntry {
  Service: string;
  Health: string;
}

const POLL_INTERVAL_MS = 2000;

// 不用相对路径:`pnpm --filter @hdmap/scripts exec` 会把 cwd 切到 scripts/ 目录,
// 相对路径 "infra/compose/docker-compose.yml" 会被解析成
// "scripts/infra/compose/docker-compose.yml"(不存在)。改为以本文件所在
// 位置(scripts/)为基准向上一级定位仓库根目录下的 compose 文件。
const repoRoot = dirname(dirname(fileURLToPath(import.meta.url)));
const composeFilePath = join(repoRoot, "infra", "compose", "docker-compose.yml");

/**
 * 轮询 `docker compose ps`,等待指定服务全部达到 healthy 状态。
 * 超时后抛出错误。每 2 秒检查一次。
 */
export async function waitForComposeHealth(
  serviceNames: string[],
  timeoutMs: number,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;

  while (Date.now() < deadline) {
    const raw = execFileSync(
      "docker",
      ["compose", "-f", composeFilePath, "ps", "--format", "json"],
      { encoding: "utf-8" },
    );

    const entries: ComposePsEntry[] = raw
      .trim()
      .split("\n")
      .filter((line) => line.length > 0)
      .map((line) => JSON.parse(line) as ComposePsEntry);

    const allHealthy = serviceNames.every((name) => {
      const entry = entries.find((e) => e.Service === name);
      return entry?.Health === "healthy";
    });

    if (allHealthy) {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, POLL_INTERVAL_MS));
  }

  throw new Error(
    `Timed out after ${timeoutMs}ms waiting for services to become healthy: ${serviceNames.join(", ")}`,
  );
}

// ESM 版"直接运行此文件时才执行"判断。用字符串比较 `file://${argv[1]}`
// 在 Windows 上会因反斜杠路径分隔符与 URL 编码差异而静默失效(M0-3 已踩过的坑),
// 这里改用 pathToFileURL 生成规范化的 file URL 再比较。
if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  const services = process.argv.slice(2);
  waitForComposeHealth(
    services.length > 0 ? services : ["postgres", "minio", "studio-api", "asset-worker"],
    120_000,
  )
    .then(() => console.log("All services healthy."))
    .catch((error: unknown) => {
      console.error(error);
      process.exit(1);
    });
}
