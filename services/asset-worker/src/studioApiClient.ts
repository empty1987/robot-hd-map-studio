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

  constructor(options: StudioApiClientOptions) {
    this.baseUrl = options.baseUrl;
  }

  // TODO(M3): 替换为服务间 mTLS 或 OAuth2 client-credentials。
  // M0 阶段 asset-worker 复用 studio-api 的 dev-only token 签发端点自证 SYSTEM_WORKER 身份。
  //
  // 每次调用都重新签发,不缓存:asset-worker 是长期运行的容器,dev token 有效期
  // 远短于容器生命周期——之前缓存过一次成功签发的 token 会导致容器运行数小时后
  // 所有后续处理请求都因 token 过期而 401(2026-08-20 用真实千万级点云测试时
  // 实测复现,`updateAssetManifest` 报 "Failed to update asset manifest: 401")。
  // 资产处理不是高频路径(每份点云一次),多一次签发请求的开销可以接受。
  async ensureToken(): Promise<string> {
    const response = await fetch(`${this.baseUrl}/api/v1/dev/tokens`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ subject: "asset-worker", roles: ["SYSTEM_WORKER"] }),
    });
    if (!response.ok) {
      throw new Error(`Failed to obtain dev token: ${response.status}`);
    }
    const body = (await response.json()) as { token: string };
    return body.token;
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
