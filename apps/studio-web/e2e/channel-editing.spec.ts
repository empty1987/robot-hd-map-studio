import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("channel editing", () => {
  test("MAP_EDITOR draws a CHANNEL with two clicks + dblclick and autosave persists it across reload", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.getByRole("button", { name: "创建通道" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // (560,308) 是 waypoint-editing.spec.ts 里已经验证过、在 multi-chunk-cloud.pcd
    // 默认取景下稳定命中点云簇的坐标(见该文件注释里对 task-9-report.md 的引用)。
    // 第二个点用同一簇附近的小幅偏移——如果这份夹具在该簇内的实际密度不足以让
    // 偏移后的坐标命中,运行本用例失败时应该用 Playwright 的 --debug 或
    // page.screenshot() 重新解码像素定位一个可靠的第二坐标,而不是盲目微调数值。
    await canvas.click({ position: { x: 560, y: 308 } });
    await canvas.click({ position: { x: 566, y: 308 } });
    await canvas.dblclick({ position: { x: 566, y: 308 } });

    await expect(page.getByTestId("channel-form")).toBeVisible();
    await page.getByLabel("方向").selectOption("FORWARD");
    // 断言实际提交给后端的 LineString 坐标数组只有 2 个点、不含双击手势产生的
    // 残留重复坐标——回归 finalizeChannelDraftPoints 曾经的 CRITICAL bug(只丢弃
    // 数组最后一个点,而 dblclick 本身会触发 2 次 click,导致末尾残留重复坐标、
    // 提交出一段零长度线段)。
    const submitResponse = page.waitForResponse(
      (response) =>
        response.url().includes("/feature-operations") && response.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认创建" }).click();
    const submitRequestBody = (await submitResponse).request().postDataJSON() as {
      operations: { payload: { geometry?: { coordinates: unknown[] } } }[];
    };
    expect(submitRequestBody.operations[0]?.payload.geometry?.coordinates).toHaveLength(2);

    await expect(page.getByTestId("status-bar")).toContainText("通道:1");
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    await page.reload();

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("通道:1", { timeout: 10_000 });
  });

  test("finishing a draw with fewer than 2 confirmed points shows an alert and produces no channel", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("tool-bar")).toBeVisible();

    await page.getByRole("button", { name: "创建通道" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // 单独 dblclick(无前置 click):浏览器会先后触发 2 次 click 再触发 dblclick,
    // 均落在同一坐标,finalizeChannelDraftPoints 剥离全部末尾连续重复坐标后剩 1
    // 个点,不足以构成合法折线(需 >=2)。
    await canvas.dblclick({ position: { x: 560, y: 308 } });

    await expect(page.getByRole("alert")).toContainText("通道至少需要 2 个落点");
    await expect(page.getByTestId("channel-form")).not.toBeVisible();
  });

  test("MAP_REVIEWER stays read-only: no 创建通道 button", async ({ page }) => {
    const { sessionId, reviewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${reviewerToken}`);

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).not.toBeAttached();
  });
});
