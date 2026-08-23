import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("zone editing", () => {
  test("MAP_EDITOR draws a ZONE with three clicks + dblclick and autosave persists it across reload", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.getByRole("button", { name: "创建区域" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // (560,308) 是 waypoint-editing.spec.ts 里已经验证过、在 multi-chunk-cloud.pcd
    // 默认取景下稳定命中点云簇的坐标(见该文件注释里对 task-9-report.md 的引用)。
    // ZONE 是多边形(>=3 顶点 + 双击收尾),第二、第三个点用同一簇附近的小幅偏移——
    // 如果这份夹具在该簇内的实际密度不足以让偏移后的坐标命中,运行本用例失败时
    // 应该用 Playwright 的 --debug 或 page.screenshot() 重新解码像素定位一个可靠的
    // 坐标,而不是盲目微调数值。
    await canvas.click({ position: { x: 560, y: 308 } });
    await canvas.click({ position: { x: 566, y: 308 } });
    await canvas.click({ position: { x: 572, y: 308 } });
    await canvas.dblclick({ position: { x: 572, y: 308 } });

    await expect(page.getByTestId("zone-form")).toBeVisible();
    // ZoneForm 的下拉 label 是"类型"(与 FacilityForm 一致),enabled 默认勾选无需操作。
    await page.getByLabel("类型").selectOption("NO_GO_ZONE");
    // 断言实际提交给后端的 Polygon 外环坐标数组恰好是 4 个点(3 个用户顶点 + 闭合
    // 首点),不含双击手势产生的残留重复坐标——回归 finalizeZoneDraftPoints 曾经的
    // CRITICAL bug(残留重复点会让闭合环中间嵌入一条退化的零长度边,提交 5 个点)。
    const submitResponse = page.waitForResponse(
      (response) =>
        response.url().includes("/feature-operations") && response.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认创建" }).click();
    const submitRequestBody = (await submitResponse).request().postDataJSON() as {
      operations: { payload: { geometry?: { coordinates: unknown[][] } } }[];
    };
    expect(submitRequestBody.operations[0]?.payload.geometry?.coordinates[0]).toHaveLength(4);

    await expect(page.getByTestId("status-bar")).toContainText("区域:1");
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    await page.reload();

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("区域:1", { timeout: 10_000 });
  });

  test("finishing a draw with fewer than 3 confirmed points shows an alert and produces no zone", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("tool-bar")).toBeVisible();

    await page.getByRole("button", { name: "创建区域" }).click();
    const canvas = page.getByTestId("scene-canvas");
    // 先 click(560,308) 追加点 A,再 dblclick(560,308):dblclick 本身会先后触发 2 次
    // click 再触发 dblclick,均落在与 A 相同的坐标,累计 points=[A,A,A]。
    // finalizeZoneDraftPoints 剥离全部末尾连续重复坐标后仅剩 [A] → 首尾重合不追加
    // → 1 点 <3 → null,提示"区域至少需要 3 个落点"。
    await canvas.click({ position: { x: 560, y: 308 } });
    await canvas.dblclick({ position: { x: 560, y: 308 } });

    await expect(page.getByRole("alert")).toContainText("区域至少需要 3 个落点");
    await expect(page.getByTestId("zone-form")).not.toBeVisible();
  });

  test("MAP_REVIEWER stays read-only: no 创建区域 button", async ({ page }) => {
    const { sessionId, reviewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${reviewerToken}`);

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).not.toBeAttached();
  });
});
