import { describe, expect, it } from "vitest";
import { describeLockStatus, describeSaveStatus } from "./statusText.js";

describe("describeLockStatus", () => {
  it("shows an acquiring message for idle/acquiring", () => {
    expect(describeLockStatus("idle", null, 0)).toContain("获取编辑锁");
    expect(describeLockStatus("acquiring", null, 0)).toContain("获取编辑锁");
  });

  it("shows remaining seconds when held", () => {
    const nowMs = new Date("2026-08-15T00:00:00Z").getTime();
    const expiresAt = "2026-08-15T00:00:30Z";
    expect(describeLockStatus("held", expiresAt, nowMs)).toContain("30s");
  });

  it("clamps remaining seconds at zero when already expired", () => {
    const nowMs = new Date("2026-08-15T00:01:00Z").getTime();
    expect(describeLockStatus("held", "2026-08-15T00:00:30Z", nowMs)).toContain("0s");
  });

  it("shows a read-only message for conflict that indicates the background retry is in progress", () => {
    expect(describeLockStatus("conflict", null, 0)).toContain("只读");
    expect(describeLockStatus("conflict", null, 0)).toContain("等待锁释放");
  });

  it("shows an unsaved-changes message for lost", () => {
    expect(describeLockStatus("lost", null, 0)).toContain("未保存");
  });
});

describe("describeSaveStatus", () => {
  it("maps each status to a non-empty label except idle", () => {
    expect(describeSaveStatus("idle")).toBe("");
    expect(describeSaveStatus("saving")).toContain("保存中");
    expect(describeSaveStatus("saved")).toContain("已保存");
    expect(describeSaveStatus("retrying")).toContain("待重试");
    expect(describeSaveStatus("error")).toContain("失败");
  });
});
