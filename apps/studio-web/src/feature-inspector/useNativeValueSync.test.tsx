import { act, cleanup, render } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { useNativeValueSync } from "./useNativeValueSync.js";

function TestInput({ onValue }: { onValue: (raw: string) => void }) {
  const ref = useNativeValueSync<HTMLInputElement>(onValue);
  return <input ref={ref} defaultValue="" data-testid="native-input" />;
}

describe("useNativeValueSync", () => {
  afterEach(() => {
    cleanup();
  });

  it("calls onValue with the DOM value when a native input event fires", () => {
    const onValue = vi.fn();
    const { getByTestId } = render(<TestInput onValue={onValue} />);
    const input = getByTestId("native-input") as HTMLInputElement;

    act(() => {
      input.value = "hello";
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });

    expect(onValue).toHaveBeenCalledWith("hello");
  });

  it("calls onValue with the DOM value when a native change event fires", () => {
    const onValue = vi.fn();
    const { getByTestId } = render(<TestInput onValue={onValue} />);
    const input = getByTestId("native-input") as HTMLInputElement;

    act(() => {
      input.value = "world";
      input.dispatchEvent(new Event("change", { bubbles: true }));
    });

    expect(onValue).toHaveBeenCalledWith("world");
  });
});
