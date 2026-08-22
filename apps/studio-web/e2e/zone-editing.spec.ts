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
    await page.getByRole("button", { name: "确认创建" }).click();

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
    // 先 click(560,308) 追加点 A,再 dblclick(560,308):dblclick 会先派发一次 click
    // (与 A 同坐标被 finalizeZoneDraftPoints 当作双击重复点丢弃),再派发 dblclick
    // 触发 finish。finishZoneDraft 调 finalize:points=[A,A重复] → slice(0,-1) → [A]
    // → 首尾重合不追加 → 1 点 <3 → null,提示"区域至少需要 3 个落点"。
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
