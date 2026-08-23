import { expect, test } from "@playwright/test";
import { registerFixture } from "./registerFixture.js";

test.describe("lock conflict across two windows", () => {
  test("second window degrades to read-only, then auto-recovers once the first window releases the lock", async ({
    browser,
  }) => {
    // 恢复断言需要等到 45s 服务端锁 TTL 过期,默认 30s 的单测超时不够,
    // 这里显式放宽到 90s(60s 恢复等待 + 其余步骤与余量)。
    test.setTimeout(90_000);

    const { sessionId, viewerToken, viewerTokenB } = await registerFixture();

    const contextA = await browser.newContext();
    const pageA = await contextA.newPage();
    await pageA.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageA.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 10_000,
    });

    // 用不同 subject 的第二个编辑者令牌(viewerTokenB)打开同一会话——编辑锁按
    // actorSubject 判定持有者,重放同一个 viewerToken 只会续期而非产生冲突,
    // 详见 registerFixture.ts 里 viewerTokenB 字段上的说明。
    const contextB = await browser.newContext();
    const pageB = await contextB.newPage();
    await pageB.goto(`/session/${sessionId}?token=${viewerTokenB}`);
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读", {
      timeout: 10_000,
    });
    await expect(pageB.getByTestId("tool-bar")).not.toBeAttached();

    // 真实的恢复机制不是"关闭页面主动释放锁"。已用网络抓包确认:App.tsx 没有
    // 客户端路由,也没有 beforeunload/pagehide 监听器,revision-store 的
    // teardown()→releaseLock() 只在 React 组件被卸载时触发——page.goto(其它地址)
    // 和 page.close() 都不会走这条分支,窗口 A 从未发出过 DELETE .../lock 请求。
    // 这里用 page.goto("about:blank") 仍然是对的触发动作,但原因不同:导航会
    // 销毁窗口 A 的 JS 执行上下文,其 15s 一次的心跳续期(renewLock)不再有代码
    // 去调用它,续期随之停止。真正让锁被释放的是服务端 45s TTL
    // (RevisionService.LOCK_TTL)在最后一次续期后自然过期,而不是显式释放;
    // 之后窗口 B 现有的 5s 轮询(LOCK_CONFLICT_RETRY_INTERVAL_MS)会在下一个
    // tick 捡到这把已释放的锁。
    await pageA.goto("about:blank");

    // 超时预算 = 45s TTL(最坏情况从上一次续期算起) + 最多 5s 到下一个轮询 tick
    // + 若干秒网络/CI 余量,取 60s。这不是放宽断言掩盖 flaky,而是把超时改成
    // 匹配这个确实比设计稿假设更慢、但真实、确定性的生产机制。
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 60_000,
    });
    await expect(pageB.getByTestId("tool-bar")).toBeVisible();

    await contextA.close();
    await contextB.close();
  });

  test("second window's tool-bar stays hidden the whole time it is read-only", async ({
    browser,
  }) => {
    const { sessionId, viewerToken, viewerTokenB } = await registerFixture();

    const contextA = await browser.newContext();
    const pageA = await contextA.newPage();
    await pageA.goto(`/session/${sessionId}?token=${viewerToken}`);
    await expect(pageA.getByTestId("edit-lock-status")).toContainText("持有中", {
      timeout: 10_000,
    });

    // 同上:第二个编辑者必须用不同 subject 的令牌,同一 subject 不会产生冲突。
    const contextB = await browser.newContext();
    const pageB = await contextB.newPage();
    await pageB.goto(`/session/${sessionId}?token=${viewerTokenB}`);
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读", {
      timeout: 10_000,
    });

    // 等一个轮询周期以上,确认在锁仍被占用期间工具栏始终不出现(不是短暂闪现)。
    await pageB.waitForTimeout(6_000);
    await expect(pageB.getByTestId("tool-bar")).not.toBeAttached();
    await expect(pageB.getByTestId("edit-lock-status")).toContainText("只读");

    await contextA.close();
    await contextB.close();
  });
});
