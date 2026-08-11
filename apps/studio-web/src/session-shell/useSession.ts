import { useQuery } from "@tanstack/react-query";
import type { MapSession } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import type { ApiClientError } from "../api-client/errors.js";

export function useSession(sessionId: string, token: string) {
  return useQuery<MapSession, ApiClientError>({
    queryKey: ["session", sessionId],
    queryFn: () => new ApiClient({ token }).get<MapSession>(`/map-sessions/${sessionId}`),
    retry: false,
  });
}
