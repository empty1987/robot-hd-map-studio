import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("network resilience", () => {
  test("a WAYPOINT created while offline is submitted immediately once the network comes back", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.context().setOffline(true);

    await page.getByRole("button", { name: "创建任务点" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // (560,308) 是 waypoint-editing.spec.ts 里已验证过、在 multi-chunk-cloud.pcd
    // 默认取景下稳定命中点云簇的坐标。
    await canvas.click({ position: { x: 560, y: 308 } });
    await expect(page.getByTestId("waypoint-form")).toBeVisible();
    // 与 brief 里的字面代码不同:WaypointForm.handleSubmit() 在提交前做字段级校验
    // (!values.taskType || !values.label.trim()),不填这两项点"确认创建"只会
    // 展开一条 role="alert" 的校验提示,onSubmit 根本不会被调用,也就不会有任何
    // 操作入队、更不会触发后续的自动保存/断网重试。这是本任务实测发现的、brief
    // 字面代码与当前源码行为不一致之处,按 waypoint-editing.spec.ts 里已验证过的
    // 填表方式补齐,而不是改动断言本身。
    await page.getByLabel("任务类型").selectOption("PATROL_POINT");
    await page.getByLabel("名称").fill("offline-wp-1");
    await page.getByRole("button", { name: "确认创建" }).click();

    // 断网期间提交失败,自动保存进入退避重试状态。与 brief 里的字面文案不同:
    // App.tsx 里 saveStatusLabel = saveMessage ?? describeSaveStatus(saveStatus),
    // NETWORK_ERROR 时 saveMessage 被设为 describeApiError(error) 的具体文案
    // "网络连接失败,请检查网络后重试"(见 api-client/errors.ts),优先级高于
    // describeSaveStatus("retrying") 的通用文案"网络中断,待重试"。实测抓到的
    // 真实渲染文本确认了这一点,断言按实际行为修正,而不是按 brief 字面文案。
    await expect(page.getByTestId("save-status")).toContainText("网络连接失败", {
      timeout: 10_000,
    });

    const offlineElapsedMs = Date.now();
    await page.context().setOffline(false);

    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 5_000 });
    // 5s 内完成断言:证明是 online 事件触发的立即重试,不是恰好等到了下一个
    // (远长于 5s 的)指数退避间隔——如果这个断言变脆弱,说明重试确实没有被
    // online 事件提前触发,不要通过放宽超时掩盖回归。
    expect(Date.now() - offlineElapsedMs).toBeLessThan(5_000);

    await expect(page.getByTestId("status-bar")).toContainText("任务点:1");

    await page.reload();
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    // 断网重放不应该丢失也不应该重复提交:重放后仍是恰好 1 个任务点。
    await expect(page.getByTestId("status-bar")).toContainText("任务点:1", { timeout: 10_000 });
  });
});
