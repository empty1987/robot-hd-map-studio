import { useMutation } from "@tanstack/react-query";
import type { ValidationRun } from "@hdmap/contracts";
import { ApiClient } from "../api-client/client.js";
import { triggerValidation } from "../api-client/validationApi.js";

/**
 * 提交校验/复检。后端 POST /validate 同步返回终态(无需轮询),所以用 useMutation
 * 一次性触发,成功后调用方拿 run.id 去 useValidationIssues 取问题列表。
 *
 * "复检"就是再次调 mutate——同一 hook,同一端点。
 */
export function useTriggerValidation(sessionId: string, token: string) {
  return useMutation<ValidationRun, Error, void>({
    mutationFn: async () => {
      // 仿 useManifest:在调用点 new ApiClient,token 不入持久存储。
      const client = new ApiClient({ token });
      return triggerValidation(client, sessionId);
    },
  });
}
