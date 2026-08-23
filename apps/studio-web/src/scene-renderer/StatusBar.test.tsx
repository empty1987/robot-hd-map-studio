import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StatusBar } from "./StatusBar.js";
import { useStreamingStatsStore } from "../point-cloud-runtime/streamingStatsStore.js";

describe("StatusBar", () => {
  afterEach(() => {
    cleanup();
    useStreamingStatsStore.getState().reset();
  });

  it("shows visible point/node count and progress percentage", () => {
    useStreamingStatsStore.getState().setStats({
      visiblePointCount: 123_456,
      visibleNodeCount: 7,
      progress: 0.5,
    });

    render(<StatusBar waypointCount={0} channelCount={0} dockCount={0} facilityCount={0} zoneCount={0} />);

    const statusBar = screen.getByTestId("status-bar");
    expect(statusBar).toHaveTextContent("可见点数:123,456");
    expect(statusBar).toHaveTextContent("可见节点:7");
    expect(statusBar).toHaveTextContent("进度:50%");
  });

  it("shows the waypoint, channel, and dock counts", () => {
    render(<StatusBar waypointCount={3} channelCount={2} dockCount={1} facilityCount={0} zoneCount={0} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("任务点:3");
    expect(screen.getByTestId("status-bar")).toHaveTextContent("通道:2");
    expect(screen.getByTestId("status-bar")).toHaveTextContent("停靠点:1");
  });

  it("shows the facility count", () => {
    render(<StatusBar waypointCount={0} channelCount={0} dockCount={0} facilityCount={1} zoneCount={0} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("设施:1");
  });

  it("shows the zone count", () => {
    render(<StatusBar waypointCount={0} channelCount={0} dockCount={0} facilityCount={0} zoneCount={1} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("区域:1");
  });
});
