import { spawn } from "node:child_process";
import { EventEmitter } from "node:events";
import { afterEach, describe, expect, it, vi } from "vitest";
import { pcdToLas } from "../src/pcdToLas.js";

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

describe("pcdToLas", () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it("spawns `pdal translate <input> <output>` and resolves on exit code 0", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.emit("close", 0);

    await expect(promise).resolves.toBeUndefined();
    expect(spawn).toHaveBeenCalledWith(
      "pdal",
      ["translate", "/tmp/work/input.pcd", "/tmp/work/input.las"],
      expect.anything(),
    );
  });

  it("rejects with stderr content when pdal exits non-zero", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.stderr.emit("data", Buffer.from("readers.pcd: unable to open file"));
    child.emit("close", 1);

    await expect(promise).rejects.toThrow(/pdal translate 失败.*退出码 1.*readers\.pcd/s);
  });

  it("rejects when the spawned process itself errors (e.g. pdal not found)", async () => {
    const child = fakeChildProcess();
    vi.mocked(spawn).mockReturnValue(child as never);

    const promise = pcdToLas({
      inputPcdPath: "/tmp/work/input.pcd",
      outputLasPath: "/tmp/work/input.las",
    });
    child.emit("error", new Error("spawn pdal ENOENT"));

    await expect(promise).rejects.toThrow(/spawn pdal ENOENT/);
  });
});
