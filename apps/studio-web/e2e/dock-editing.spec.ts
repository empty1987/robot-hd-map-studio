import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("dock editing", () => {
  test("MAP_EDITOR creates a DOCK and autosave persists it across reload", async ({ page }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    await page.getByRole("button", { name: "创建停靠点" }).click();
    // (560,308) 是 waypoint-editing.spec.ts 里已经验证过、在 multi-chunk-cloud.pcd
    // 默认取景下稳定命中点云簇的坐标,DOCK 走的是与 WAYPOINT 完全相同的单击拾取
    // 路径,复用同一个坐标。
    await page.getByTestId("scene-canvas").click({ position: { x: 560, y: 308 } });

    await expect(page.getByTestId("dock-form")).toBeVisible();
    await page.getByLabel("类型").selectOption("CHARGING");
    await page.getByLabel("定位锚点").check();
    await page.getByRole("button", { name: "确认创建" }).click();

    await expect(page.getByTestId("status-bar")).toContainText("停靠点:1");
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 10_000 });

    await page.reload();

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("停靠点:1", { timeout: 10_000 });
  });

  test("blocks ground pick and shows an alert when the pick misses the point cloud", async ({
    page,
  }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("tool-bar")).toBeVisible();

    await page.getByRole("button", { name: "创建停靠点" }).click();
    await page.getByTestId("scene-canvas").click({ position: { x: 5, y: 5 } });

    await expect(page.getByRole("alert")).toContainText("无法确定落点");
    await expect(page.getByTestId("dock-form")).not.toBeVisible();
  });

  test("MAP_REVIEWER stays read-only: no 创建停靠点 button", async ({ page }) => {
    const { sessionId, reviewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${reviewerToken}`);

    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("tool-bar")).not.toBeAttached();
  });
});
