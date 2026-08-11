import { writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));

function mulberry32(seed) {
  return function () {
    seed |= 0;
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const rand = mulberry32(42);
const points = [];
// 跨 4 个 10m x 10m 网格 chunk:(0,0)/(1,0)/(0,1)/(1,1)。
for (let i = 0; i < 800; i++) {
  const x = rand() * 20;
  const y = rand() * 20;
  const z = 0.5 + rand() * 1.5;
  points.push([x, y, z]);
}

const header = [
  "# .PCD v0.7 - Point Cloud Data file format",
  "VERSION 0.7",
  "FIELDS x y z",
  "SIZE 4 4 4",
  "TYPE F F F",
  "COUNT 1 1 1",
  `WIDTH ${points.length}`,
  "HEIGHT 1",
  "VIEWPOINT 0 0 0 1 0 0 0",
  `POINTS ${points.length}`,
  "DATA ascii",
];
const body = points.map(([x, y, z]) => `${x.toFixed(4)} ${y.toFixed(4)} ${z.toFixed(4)}`);
writeFileSync(join(__dirname, "multi-chunk-cloud.pcd"), header.concat(body).join("\n") + "\n");

const trajectory = [
  { sequence: 0, position: [1, 1, 1], headingDeg: 0, timestamp: "2026-08-10T00:00:00Z" },
  { sequence: 1, position: [10, 1, 1], headingDeg: 90, timestamp: "2026-08-10T00:00:05Z" },
  { sequence: 2, position: [10, 10, 1], headingDeg: 180, timestamp: "2026-08-10T00:00:10Z" },
  { sequence: 3, position: [1, 10, 1], headingDeg: 270, timestamp: "2026-08-10T00:00:15Z" },
];
writeFileSync(
  join(__dirname, "multi-chunk-trajectory.json"),
  JSON.stringify(trajectory, null, 2) + "\n",
);

console.log(`Generated ${points.length} points across 4 grid chunks.`);
