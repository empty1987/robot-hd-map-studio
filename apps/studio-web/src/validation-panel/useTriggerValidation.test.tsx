import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook, waitFor } from "@testing-library/react";
import { type ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { useTriggerValidation } from "./useTriggerValidation.js";

// 仿 useManifest:hook 内部 new ApiClient({token})。这里 mock validationApi 的
// 顶层函数,使其返回固定 run,而非真实网络。
vi.mock("../api-client/validationApi.js", () => ({
  triggerValidation: vi.fn().mockResolvedValue({ id: "run-1", status: "PASSED" }),
}));

function wrapper({ children }: { children: ReactNode }) {
  const queryClient = new QueryClient();
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;
}

describe("useTriggerValidation", () => {
  it("mutate 调用 triggerValidation 并在 onSuccess 暴露返回的 runId", async () => {
    const { result } = renderHook(() => useTriggerValidation("session-1", "tok-1"), {
      wrapper,
    });

    let capturedRunId: string | undefined;
    act(() => {
      result.current.mutate(undefined, {
        onSuccess: (run) => {
          capturedRunId = run.id;
        },
      });
    });

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(capturedRunId).toBe("run-1");
  });
});
