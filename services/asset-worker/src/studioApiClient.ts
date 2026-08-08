export interface StudioApiClientOptions {
  baseUrl: string;
}

/**
 * studio-api 的最小 HTTP 客户端。M0 阶段只用于两件事:
 * 1. 换取一个 dev-only token 自证 SYSTEM_WORKER 身份;
 * 2. 处理完成后回调 PATCH manifest 端点,把 manifestUri 写回资产记录。
 */
export class StudioApiClient {
  private readonly baseUrl: string;
  private token: string | null = null;

  constructor(options: StudioApiClientOptions) {
    this.baseUrl = options.baseUrl;
  }

  // TODO(M3): 替换为服务间 mTLS 或 OAuth2 client-credentials。
  // M0 阶段 asset-worker 复用 studio-api 的 dev-only token 签发端点自证 SYSTEM_WORKER 身份。
  async ensureToken(): Promise<string> {
    if (this.token) {
      return this.token;
    }
    const response = await fetch(`${this.baseUrl}/api/v1/dev/tokens`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ subject: "asset-worker", roles: ["SYSTEM_WORKER"] }),
    });
    if (!response.ok) {
      throw new Error(`Failed to obtain dev token: ${response.status}`);
    }
    const body = (await response.json()) as { token: string };
    this.token = body.token;
    return this.token;
  }

  async updateAssetManifest(assetId: string, manifestUri: string): Promise<void> {
    const token = await this.ensureToken();
    const response = await fetch(
      `${this.baseUrl}/api/v1/gateway/assets/${assetId}/manifest`,
      {
        method: "PATCH",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ manifestUri }),
      },
    );
    if (!response.ok) {
      throw new Error(`Failed to update asset manifest: ${response.status}`);
    }
  }
}
