import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("validation flow", () => {
  // 退出门槛(M2-4):注入通道断连 → 校验 BLOCKED → TOPO-201 在列表 → 点击 → 相机飞到锚点 → 修复 → 复检 PASSED
  test("MAP_EDITOR 提交校验看到 BLOCKED 问题,点击定位,修复后复检 PASSED", async ({
    page,
  }) => {
    test.setTimeout(120_000);
    const { sessionId, viewerToken } = await registerFixture();

    await page.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(page.getByTestId("scene-canvas")).toBeVisible();
    await expect(page.getByTestId("edit-lock-status")).toContainText("持有中", { timeout: 10_000 });

    const canvas = page.getByTestId("scene-canvas");

    // 画两条端点不相邻的通道 → TOPO-201(通道端点孤立)。
    // 坐标经 debug-scan.spec.ts 扫描确认在 y=308 行命中点云簇的 x 值:
    // 480, 520, 560, 640, 760, 800。
    // 点云覆盖 0-20m(X/Y),屏幕 1264px 宽 → 1px ≈ 0.053m。
    // 通道端点间距需 >1.0m(避免 GEO-106"总长度<1.0m") → 需 ≥20px 间距。
    // 两条通道的端点需互相距 >0.5m(TOPO-201 孤立判定) → 需 ≥10px,实测间距 40px 足够。
    // DOCK 需距最近通道 ≤3.0m(TOPO-204) → 需 ≤57px,DOCK 放在通道 B 端点上距离为 0。
    //
    // 通道 A:(480,308)→(520,308),间距 40px ≈ 2.1m(>1.0m,避开 GEO-106)
    await page.getByRole("button", { name: "创建通道" }).click();
    await canvas.click({ position: { x: 480, y: 308 } });
    await canvas.click({ position: { x: 520, y: 308 } });
    await canvas.dblclick({ position: { x: 520, y: 308 } });
    await page.getByLabel("方向").selectOption("FORWARD");
    // 用 waitForResponse 确保服务端真正收到并处理了创建操作,而非依赖"已保存"
    // 文案(可能残留上一条通道保存后的陈旧状态)。
    const channelAResponse = page.waitForResponse(
      (r) => r.url().includes("/feature-operations") && r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认创建" }).click();
    const channelAResult = await channelAResponse;
    expect(channelAResult.ok()).toBeTruthy();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 15_000 });
    await expect(page.getByTestId("status-bar")).toContainText("通道:1");

    // 通道 B:(560,308)→(640,308),间距 80px ≈ 4.2m;与通道 A 最近端点距 40px ≈ 2.1m(>0.5m,触发 TOPO-201)
    await page.getByRole("button", { name: "创建通道" }).click();
    await canvas.click({ position: { x: 560, y: 308 } });
    await canvas.click({ position: { x: 640, y: 308 } });
    await canvas.dblclick({ position: { x: 640, y: 308 } });
    await expect(page.getByTestId("channel-form")).toBeVisible({ timeout: 10_000 });
    await page.getByLabel("方向").selectOption("FORWARD");
    const channelBResponse = page.waitForResponse(
      (r) => r.url().includes("/feature-operations") && r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认创建" }).click();
    const channelBResult = await channelBResponse;
    expect(channelBResult.ok()).toBeTruthy();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 15_000 });
    await expect(page.getByTestId("status-bar")).toContainText("通道:2");

    // 创建一个 DOCK 并标记为定位锚点(否则 BIZ-301"缺少定位锚点"会阻止复检通过)。
    // (560,308)是通道 B 左端点,DOCK 与通道 B 距离 0m、与通道 A 右端点(520)距离 ≈2.1m,
    // 均 <3.0m(TOPO-204 容差),删掉任一通道后 DOCK 仍距剩余通道 ≤2.1m。
    await page.getByRole("button", { name: "创建停靠点" }).click();
    await canvas.click({ position: { x: 560, y: 308 } });
    await expect(page.getByTestId("dock-form")).toBeVisible({ timeout: 10_000 });
    await page.getByLabel("类型").selectOption("充电点");
    await page.getByLabel("定位锚点").check();
    const dockResponse = page.waitForResponse(
      (r) => r.url().includes("/feature-operations") && r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认创建" }).click();
    const dockResult = await dockResponse;
    expect(dockResult.ok()).toBeTruthy();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 15_000 });
    await expect(page.getByTestId("status-bar")).toContainText("停靠点:1");

    // 提交校验
    await page.getByRole("button", { name: "提交校验" }).click();

    // 断言 BLOCKED + TOPO-201 在列表
    await expect(page.getByTestId("validation-panel")).toContainText("阻断", { timeout: 30_000 });
    await expect(page.getByTestId("validation-panel")).toContainText("TOPO-201");

    // 点击 TOPO-201 问题行 → 相机飞到锚点(调试钩子断言)
    await page.getByText("TOPO-201").first().click();
    await expect(async () => {
      const target = await page.evaluate(() =>
        (window as unknown as { __cameraFocusTarget?: unknown }).__cameraFocusTarget,
      );
      expect(target).toBeTruthy();
    }).toPass({ timeout: 10_000 });

    // 修复:删除被 TOPO-201 选中的通道(任一通道删除后 TOPO-201/202 被 len<2 guard 跳过)。
    // 点击 TOPO-201 时 IssueRow 调 focusOn(anchor, featureId),
    // SceneCanvas 的 focusTarget useEffect 已 selectFeature(channelId) 选中该通道,
    // FeatureInspectorPanel 会自动弹出编辑表单——无需再手动点击 canvas 选 marker。
    await expect(page.getByTestId("channel-form")).toBeVisible({ timeout: 10_000 });
    // FeatureFormShell 的删除是两步:点"删除"弹出"确认删除?",再点"确认"才真正触发 onDelete。
    // waitForResponse 必须在点"确认"之前注册,否则会错过响应。
    await page.getByRole("button", { name: "删除" }).click();
    const deleteResponse = page.waitForResponse(
      (r) => r.url().includes("/feature-operations") && r.request().method() === "POST",
    );
    await page.getByRole("button", { name: "确认" }).click();
    const deleteResult = await deleteResponse;
    expect(deleteResult.ok()).toBeTruthy();
    await expect(page.getByTestId("save-status")).toContainText("已保存", { timeout: 15_000 });

    // 复检
    await page.getByRole("button", { name: "复检" }).click();
    await expect(page.getByTestId("validation-panel")).toContainText("通过", { timeout: 30_000 });
  });
});
