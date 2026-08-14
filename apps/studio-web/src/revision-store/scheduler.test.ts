import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createScheduler, networkRetryDelay } from "./scheduler.js";

describe("createScheduler", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("calls the callback after the delay", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(999);
    expect(fn).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it("re-scheduling before the delay elapses resets the timer (debounce semantics)", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(500);
    scheduler.schedule(fn, 1000);
    vi.advanceTimersByTime(999);
    expect(fn).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it("cancel prevents a pending callback from firing", () => {
    const scheduler = createScheduler();
    const fn = vi.fn();

    scheduler.schedule(fn, 1000);
    scheduler.cancel();
    vi.advanceTimersByTime(2000);
    expect(fn).not.toHaveBeenCalled();
  });
});

describe("networkRetryDelay", () => {
  it("doubles the delay per attempt, capped at 30s", () => {
    expect(networkRetryDelay(0)).toBe(1000);
    expect(networkRetryDelay(1)).toBe(2000);
    expect(networkRetryDelay(2)).toBe(4000);
    expect(networkRetryDelay(10)).toBe(30_000);
  });
});
