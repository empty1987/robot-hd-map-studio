import { useQuery } from "@tanstack/react-query";
import type { ValidationIssue } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { listValidationIssues } from "../api-client/validationApi.js";

/**
 * 获取某次校验运行的问题列表。与 useManifest 同构(只读服务端数据)。
 * runId 为 null(尚未提交校验)时 enabled:false,不发请求。
 */
export function useValidationIssues(runId: string | null, token: string) {
  return useQuery<ValidationIssue[], Error>({
    queryKey: ["validation-issues", runId],
    queryFn: async () => {
      const client = new ApiClient({ token });
      return listValidationIssues(client, runId!);
    },
    enabled: runId !== null,
  });
}
