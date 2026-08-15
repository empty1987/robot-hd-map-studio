import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("waypoint editing", () => {
  test("MAP_EDITOR creates a WAYPOINT and autosave persists it across reload", async ({ page }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.getByRole("button", { name: "创建任务点" }).click();
    // {x:400,y:300}(画布正中心)在 CORS 修复后实测稳定不命中——multi-chunk-cloud.pcd
    // 在默认取景下渲染出的是 4 个稀疏点云簇,并不覆盖画布几何中心。(560,308) 是从
    // 真实截图里解码像素、定位到其中一个点云簇再做网格微调后找到的坐标,在 5 次独立
    // 全新会话上重复验证均稳定命中,详见 task-9-report.md 的"点击坐标"章节。
    await page.getByTestId("scene-canvas").click({ position: { x: 560, y: 308 } });

    await expect(page.getByTestId("waypoint-form")).toBeVisible();
    await page.getByLabel("任务类型").selectOption("PATROL_POINT");
    await page.getByLabel("名称").fill("gate-1");
    await page.getByRole("button", { name: "确认创建" }).click();

    await expect(page.getByTestId("status-bar")).toContainText("任务点:1");
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    await page.reload();

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("任务点:1", { timeout: 10_000 });
  });

  test("blocks ground pick and shows an alert when the pick misses the point cloud", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("tool-bar")).toBeVisible();

    await page.getByRole("button", { name: "创建任务点" }).click();
    // 画布左上角远离点云,期望拾取未命中。
    await page.getByTestId("scene-canvas").click({ position: { x: 5, y: 5 } });

    await expect(page.getByRole("alert")).toContainText("无法确定落点");
    await expect(page.getByTestId("waypoint-form")).not.toBeVisible();
  });

  test("MAP_REVIEWER stays read-only: no editor tools, no inspector panel", async ({ page }) => {
    const { sessionId, reviewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${reviewerToken}`);

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).not.toBeAttached();
    await expect(page.getByTestId("waypoint-form")).not.toBeAttached();
    await expect(page.getByTestId("edit-lock-status")).toContainText("只读", { timeout: 10_000 });
  });
});
