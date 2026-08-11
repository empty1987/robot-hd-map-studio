import { mkdirSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { generateDemoPointCloud } from "./fixtures/generateDemoPointCloud.js";

const scriptDir = dirname(fileURLToPath(import.meta.url));
const outDir = join(scriptDir, "..", "docs", "fixtures", "demo-park-a");

mkdirSync(outDir, { recursive: true });

const { pcdText, trajectory } = generateDemoPointCloud();

writeFileSync(join(outDir, "point-cloud.pcd"), pcdText, "utf-8");
writeFileSync(join(outDir, "trajectory.json"), JSON.stringify(trajectory, null, 2) + "\n", "utf-8");

console.log(`Wrote fixture files to ${outDir}`);
