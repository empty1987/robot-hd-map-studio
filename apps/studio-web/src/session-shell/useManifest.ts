import { useQuery } from "@tanstack/react-query";
import type { PointCloudManifest } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { ApiClientError } from "../api-client/errors.js";

/** manifest 未就绪(409 MANIFEST_NOT_READY)时应继续轮询;其他错误不重试。 */
export function shouldRetryManifestFetch(error: unknown): boolean {
  return error instanceof ApiClientError && error.code === "MANIFEST_NOT_READY";
}

const MAX_RETRY_DELAY_MS = 30_000;

/** 指数退避:1s → 2s → 4s → ... 最多 30s。 */
export function manifestRetryDelay(attemptIndex: number): number {
  return Math.min(1000 * 2 ** attemptIndex, MAX_RETRY_DELAY_MS);
}

export function useManifest(sessionId: string, token: string) {
  return useQuery<PointCloudManifest, ApiClientError>({
    queryKey: ["manifest", sessionId],
    queryFn: () =>
      new ApiClient({ token }).get<PointCloudManifest>(
        `/map-sessions/${sessionId}/point-cloud/manifest`,
      ),
    retry: (_failureCount, error) => shouldRetryManifestFetch(error),
    retryDelay: manifestRetryDelay,
  });
}
