import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("session viewer", () => {
  test("renders point cloud and trajectory for an authorized viewer", async ({ page }) => {
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);

    await expect(page.getByTestId("session-top-bar")).toContainText(sessionId);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("status-bar")).toContainText("区块加载:4/4", {
      timeout: 15_000,
    });

    await expect(page).toHaveScreenshot("session-viewer-loaded.png", {
      maxDiffPixelRatio: 0.05,
    });
  });

  test("blocks access for a token without a viewer role", async ({ page }) => {
    const { sessionId, wrongRoleToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${wrongRoleToken}`);

    await expect(page.getByTestId("session-error")).toBeVisible();
    await expect(page.getByTestId("scene-canvas")).not.toBeAttached();
  });

  test("blocks access when the URL has no token", async ({ page }) => {
    const { sessionId } = await registerFixture();

    await page.goto(`/session/${sessionId}`);

    await expect(page.getByRole("alert")).toContainText("无效的会话链接");
  });
});
