import { describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import { getValidationRun, listValidationIssues, triggerValidation } from "./validationApi.js";

// 仿 revisionApi.test.ts 的 fakeClient:只 stub 用到的方法
function fakeClient() {
  return {
    get: vi.fn(),
    post: vi.fn(),
    del: vi.fn(),
  } as unknown as ApiClient;
}

describe("validationApi", () => {
  it("triggerValidation posts to the session validate endpoint with empty body", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ id: "run-1", status: "PASSED" });

    const result = await triggerValidation(client, "session-1");

    expect(client.post).toHaveBeenCalledWith(
      "/map-sessions/session-1/revision/validate",
      {},
    );
    expect(result).toEqual({ id: "run-1", status: "PASSED" });
  });

  it("getValidationRun gets the validation-run detail endpoint", async () => {
    const client = fakeClient();
    (client.get as ReturnType<typeof vi.fn>).mockResolvedValue({ id: "run-1", status: "BLOCKED" });

    const result = await getValidationRun(client, "run-1");

    expect(client.get).toHaveBeenCalledWith("/validation-runs/run-1");
    expect(result).toEqual({ id: "run-1", status: "BLOCKED" });
  });

  it("listValidationIssues gets the validation-run issues endpoint", async () => {
    const client = fakeClient();
    const issues = [{ code: "TOPO-201", severity: "BLOCKING", anchor: { x: 1, y: 2, z: 0 } }];
    (client.get as ReturnType<typeof vi.fn>).mockResolvedValue(issues);

    const result = await listValidationIssues(client, "run-1");

    expect(client.get).toHaveBeenCalledWith("/validation-runs/run-1/issues");
    expect(result).toEqual(issues);
  });
});
