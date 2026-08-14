import { describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client.js";
import {
  acquireOrRenewLock,
  getRevision,
  listFeatures,
  releaseLock,
  submitFeatureOperations,
} from "./revisionApi.js";

function fakeClient() {
  return {
    get: vi.fn(),
    post: vi.fn(),
    del: vi.fn(),
  } as unknown as ApiClient;
}

describe("revisionApi", () => {
  it("acquireOrRenewLock posts to the session lock endpoint with an empty body", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ revisionId: "r1" });

    const result = await acquireOrRenewLock(client, "session-1");

    expect(client.post).toHaveBeenCalledWith("/map-sessions/session-1/revision/lock", {});
    expect(result).toEqual({ revisionId: "r1" });
  });

  it("releaseLock deletes with the lock token header", async () => {
    const client = fakeClient();

    await releaseLock(client, "rev-1", "lock-1");

    expect(client.del).toHaveBeenCalledWith("/map-revisions/rev-1/lock", {
      "X-Lock-Token": "lock-1",
    });
  });

  it("submitFeatureOperations posts the request body with the lock token header", async () => {
    const client = fakeClient();
    (client.post as ReturnType<typeof vi.fn>).mockResolvedValue({ version: 1, appliedCount: 1 });
    const request = { expectedVersion: 0, operations: [] };

    const result = await submitFeatureOperations(client, "rev-1", "lock-1", request);

    expect(client.post).toHaveBeenCalledWith(
      "/map-revisions/rev-1/feature-operations",
      request,
      { "X-Lock-Token": "lock-1" },
    );
    expect(result).toEqual({ version: 1, appliedCount: 1 });
  });

  it("getRevision gets the revision detail endpoint", async () => {
    const client = fakeClient();

    await getRevision(client, "rev-1");

    expect(client.get).toHaveBeenCalledWith("/map-revisions/rev-1");
  });

  it("listFeatures gets the features list endpoint", async () => {
    const client = fakeClient();

    await listFeatures(client, "rev-1");

    expect(client.get).toHaveBeenCalledWith("/map-revisions/rev-1/features");
  });
});
