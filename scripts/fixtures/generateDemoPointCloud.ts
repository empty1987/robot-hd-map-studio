import type { TrajectoryKeyframe } from "@hdmap/contracts";

export interface DemoFixture {
  pcdText: string;
  trajectory: TrajectoryKeyframe[];
}

/**
 * 生成一段完全合成、去标识化的"巡逻通道"演示点云:一条沿 X 轴延伸 40 米、
 * 宽 3 米的地面带状点云(轻微正弦起伏模拟地面粗糙度),两组模拟墙体/门岗的
 * 竖直点簇。全程无随机数,保证多次生成字节级一致,便于测试和 git diff 审查。
 *
 * 步进值统一取 0.5(2 的负幂),在 IEEE 754 双精度下可精确表示,
 * 因此循环累加不会产生浮点漂移,点数恒定为 81*7 + 25 + 25 = 617。
 */
export function generateDemoPointCloud(): DemoFixture {
  const points: Array<[number, number, number]> = [];

  // 地面带:x [0,40] 步进0.5,y [-1.5,1.5] 步进0.5。
  for (let x = 0; x <= 40; x += 0.5) {
    for (let y = -1.5; y <= 1.5; y += 0.5) {
      const z = Number((0.02 * Math.sin(x / 4)).toFixed(4));
      points.push([roundMeters(x), roundMeters(y), z]);
    }
  }

  // 左侧墙体(模拟建筑边缘):x [10,12],y=3,z [0,2]。
  for (let x = 10; x <= 12; x += 0.5) {
    for (let z = 0; z <= 2; z += 0.5) {
      points.push([roundMeters(x), 3, roundMeters(z)]);
    }
  }

  // 门岗标记点簇:x [28,30],y=-3,z [0,2]。
  for (let x = 28; x <= 30; x += 0.5) {
    for (let z = 0; z <= 2; z += 0.5) {
      points.push([roundMeters(x), -3, roundMeters(z)]);
    }
  }

  const pcdText = buildAsciiPcd(points);

  const trajectory: TrajectoryKeyframe[] = [];
  let sequence = 0;
  for (let x = 0; x <= 40; x += 2) {
    trajectory.push({
      sequence,
      position: [roundMeters(x), 0, 0.5],
      headingDeg: 0,
      // 固定基准时刻 + 每帧 1 秒,保证时间戳同样是确定性的。
      timestamp: new Date(Date.UTC(2026, 7, 11, 0, 0, sequence)).toISOString(),
    });
    sequence += 1;
  }

  return { pcdText, trajectory };
}

/** 统一到毫米级精度,消除浮点尾数噪声,保证输出字节稳定。 */
function roundMeters(value: number): number {
  return Math.round(value * 1000) / 1000;
}

/** 按 PCD v0.7 ASCII 格式拼装文本,字段固定为 x/y/z 三个 float。 */
function buildAsciiPcd(points: Array<[number, number, number]>): string {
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
  ].join("\n");

  const body = points.map(([x, y, z]) => `${x} ${y} ${z}`).join("\n");
  return `${header}\n${body}\n`;
}
