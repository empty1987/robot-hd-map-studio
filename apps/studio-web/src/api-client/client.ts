import type { ApiError } from "@hdmap/contracts";
import { ApiClientError } from "./errors.js";

const DEFAULT_BASE_URL =
  (import.meta.env.VITE_STUDIO_API_URL as string | undefined) ?? "http://localhost:8080/api/v1";

export interface ApiClientOptions {
  baseUrl?: string;
  token: string;
}

/**
 * 面向 studio-api 的最小 REST 封装:注入 Authorization 头,把非 2xx 响应统一
 * 解析为 ApiClientError(服务端返回 ApiError JSON 时保留 code/message/traceId;
 * 网络层失败或响应体不是合法 JSON 时归类为 NETWORK_ERROR)。
 */
export class ApiClient {
  private readonly baseUrl: string;
  private readonly token: string;

  constructor(options: ApiClientOptions) {
    this.baseUrl = options.baseUrl ?? DEFAULT_BASE_URL;
    this.token = options.token;
  }

  async get<T>(path: string): Promise<T> {
    const response = await this.request(path, {});
    if (!response.ok) {
      throw await toApiClientError(response);
    }
    return parseJson<T>(response);
  }

  async post<T>(
    path: string,
    body: unknown,
    headers: Record<string, string> = {},
  ): Promise<T> {
    const response = await this.request(path, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...headers },
      body: JSON.stringify(body),
    });
    if (!response.ok) {
      throw await toApiClientError(response);
    }
    return parseJson<T>(response);
  }

  async del(path: string, headers: Record<string, string> = {}): Promise<void> {
    const response = await this.request(path, { method: "DELETE", headers });
    if (!response.ok) {
      throw await toApiClientError(response);
    }
  }

  private async request(path: string, init: RequestInit): Promise<Response> {
    try {
      return await fetch(`${this.baseUrl}${path}`, {
        ...init,
        headers: { Authorization: `Bearer ${this.token}`, ...init.headers },
      });
    } catch {
      throw new ApiClientError({
        code: "NETWORK_ERROR",
        message: "网络连接失败",
        status: null,
        traceId: null,
      });
    }
  }
}

async function parseJson<T>(response: Response): Promise<T> {
  try {
    return (await response.json()) as T;
  } catch {
    throw new ApiClientError({
      code: "NETWORK_ERROR",
      message: `响应解析失败(HTTP ${response.status})`,
      status: response.status,
      traceId: null,
    });
  }
}

async function toApiClientError(response: Response): Promise<ApiClientError> {
  try {
    const body = (await response.json()) as ApiError;
    return new ApiClientError({
      code: body.code,
      message: body.message,
      status: response.status,
      traceId: body.traceId,
    });
  } catch {
    return new ApiClientError({
      code: "NETWORK_ERROR",
      message: `请求失败(HTTP ${response.status})`,
      status: response.status,
      traceId: null,
    });
  }
}
