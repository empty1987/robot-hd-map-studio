import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { renderHook, waitFor } from "@testing-library/react";
import { type ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { useValidationIssues } from "./useValidationIssues.js";

const mockListValidationIssues = vi.fn();

vi.mock("../api-client/validationApi.js", () => ({
  listValidationIssues: (...args: unknown[]) => mockListValidationIssues(...args),
}));

function wrapper({ children }: { children: ReactNode }) {
  const queryClient = new QueryClient();
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>;
}

describe("useValidationIssues", () => {
  it("runId 为 null 时不发起请求(enabled false)", () => {
    mockListValidationIssues.mockResolvedValue([]);
    renderHook(() => useValidationIssues(null, "tok-1"), { wrapper });

    expect(mockListValidationIssues).not.toHaveBeenCalled();
  });

  it("runId 非 null 时请求问题列表", async () => {
    const issues = [{ code: "TOPO-201", severity: "BLOCKING", anchor: { x: 1, y: 2, z: 0 } }];
    mockListValidationIssues.mockResolvedValue(issues);

    const { result } = renderHook(() => useValidationIssues("run-1", "tok-1"), { wrapper });

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(mockListValidationIssues).toHaveBeenCalledWith(expect.anything(), "run-1");
    expect(result.current.data).toEqual(issues);
  });
});
