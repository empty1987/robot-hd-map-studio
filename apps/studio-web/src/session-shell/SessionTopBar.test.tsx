import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { SessionTopBar } from "./SessionTopBar.js";

const session = {
  id: "s1",
  projectId: "p1",
  status: "ASSET_INGESTED" as const,
  createdAt: "2026-08-10T00:00:00Z",
  pointCloudAssetId: "asset-1",
  createdBy: null,
};

describe("SessionTopBar", () => {
  afterEach(() => {
    cleanup();
  });

  it("renders session id and status", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("会话:s1");
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("状态:ASSET_INGESTED");
  });

  it("shows placeholder when manifest not loaded yet", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.getByTestId("session-top-bar")).toHaveTextContent("点云:加载中或尚未绑定");
  });

  it("renders manifest srid/origin/assetId when available", () => {
    render(
      <SessionTopBar
        session={session}
        manifest={{
          pointCloudAssetId: "asset-1",
          srid: 4547,
          origin: { srid: 4547, x: 1.5, y: 2.5, z: 0.25 },
        }}
      />,
    );
    const bar = screen.getByTestId("session-top-bar");
    expect(bar).toHaveTextContent("点云资产:asset-1");
    expect(bar).toHaveTextContent("坐标系:EPSG:4547");
    expect(bar).toHaveTextContent("原点:(1.50, 2.50, 0.25)");
  });

  it("renders edit lock and save status labels when provided", () => {
    render(
      <SessionTopBar
        session={session}
        manifest={null}
        editLockLabel="编辑锁:持有中(剩余 30s)"
        saveStatusLabel="已保存"
      />,
    );
    expect(screen.getByTestId("edit-lock-status")).toHaveTextContent("剩余 30s");
    expect(screen.getByTestId("save-status")).toHaveTextContent("已保存");
  });

  it("omits the lock/save status spans when labels are not provided", () => {
    render(<SessionTopBar session={session} manifest={null} />);
    expect(screen.queryByTestId("edit-lock-status")).not.toBeInTheDocument();
    expect(screen.queryByTestId("save-status")).not.toBeInTheDocument();
  });
});
