import { spawn } from "node:child_process";
import { EventEmitter } from "node:events";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { convertToOctree } from "../src/convertToOctree.js";

vi.mock("node:child_process", () => ({ spawn: vi.fn() }));

function fakeChildProcess() {
  const child = new EventEmitter() as EventEmitter & {
    stdout: EventEmitter;
    stderr: EventEmitter;
  };
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  return child;
}

describe("convertToOctree", () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it("spawns PotreeConverter with -m random by default and resolves output paths", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
    });
    child.emit("close", 0);

    await expect(promise).resolves.toEqual({
      metadataPath: join("/tmp/work/octree", "metadata.json"),
      octreePath: join("/tmp/work/octree", "octree.bin"),
      hierarchyPath: join("/tmp/work/octree", "hierarchy.bin"),
    });
    expect(spawn).toHaveBeenCalledWith(
      "/usr/local/bin/PotreeConverter",
      ["/tmp/work/input.las", "-o", "/tmp/work/octree", "-m", "random"],
      expect.anything(),
    );
  });

  it("honors an explicit samplingMethod override", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
      samplingMethod: "poisson",
    });
    child.emit("close", 0);
    await promise;

    expect(spawn).toHaveBeenCalledWith(
      "/usr/local/bin/PotreeConverter",
      ["/tmp/work/input.las", "-o", "/tmp/work/octree", "-m", "poisson"],
      expect.anything(),
    );
  });

  it("rejects with stderr content when PotreeConverter exits non-zero", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = convertToOctree({
      inputLasPath: "/tmp/work/input.las",
      outputDir: "/tmp/work/octree",
    });
    child.stderr.emit("data", Buffer.from("ERROR: could not open input.las"));
    child.emit("close", 1);

    await expect(promise).rejects.toThrow(/PotreeConverter 失败.*退出码 1.*could not open/s);
  });
});
