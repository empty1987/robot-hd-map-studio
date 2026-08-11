import { describe, expect, it } from "vitest";
import { parseSessionUrl } from "./parseSessionUrl.js";

describe("parseSessionUrl", () => {
  it("parses sessionId from path and token from query string", () => {
    const result = parseSessionUrl({ pathname: "/session/abc-123", search: "?token=jwt-xyz" });
    expect(result).toEqual({ sessionId: "abc-123", token: "jwt-xyz" });
  });

  it("returns null when path doesn't match /session/{id}", () => {
    expect(parseSessionUrl({ pathname: "/", search: "?token=jwt-xyz" })).toBeNull();
  });

  it("returns null when token query param is missing", () => {
    expect(parseSessionUrl({ pathname: "/session/abc-123", search: "" })).toBeNull();
  });
});
