import { expect, test } from "@playwright/test";

test("in-memory PointCloudOctree constructs and renders without any network fetch", async ({
  page,
}) => {
  const pointCloudRequests: string[] = [];
  page.on("request", (request) => {
    const url = request.url();
    if (url.includes("cloud.js") || url.includes(".bin") || url.includes("hierarchy")) {
      pointCloudRequests.push(url);
    }
  });

  const consoleErrors: string[] = [];
  page.on("console", (msg) => {
    if (msg.type() === "error") {
      consoleErrors.push(msg.text());
    }
  });

  await page.goto("/e2e/spike/index.html");
  await page.waitForFunction(() => window.__spikeResult !== undefined, { timeout: 10_000 });

  const result = await page.evaluate(() => window.__spikeResult);

  expect(result?.error).toBeNull();
  expect(result?.constructed).toBe(true);
  expect(result?.numVisiblePoints).toBeGreaterThan(0);
  expect(pointCloudRequests).toEqual([]);
  expect(consoleErrors).toEqual([]);
});
