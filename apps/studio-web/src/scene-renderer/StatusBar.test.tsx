import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { StatusBar } from "./StatusBar.js";
import { useLoadingStatsStore } from "../point-cloud-runtime/loadingStatsStore.js";

describe("StatusBar", () => {
  afterEach(() => {
    cleanup();
    useLoadingStatsStore.getState().reset();
  });

  it("shows loaded/total chunk counts", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "loaded");
    useLoadingStatsStore.getState().setChunkStatus("b", "loading");

    render(<StatusBar waypointCount={0} />);

    expect(screen.getByTestId("status-bar")).toHaveTextContent("区块加载:1/2");
  });

  it("shows a warning when some chunks failed to load", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "failed");

    render(<StatusBar waypointCount={0} />);

    expect(screen.getByRole("alert")).toHaveTextContent("部分区块加载失败:1");
  });

  it("does not show a warning when nothing failed", () => {
    useLoadingStatsStore.getState().setChunkStatus("a", "loaded");

    render(<StatusBar waypointCount={0} />);

    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("shows the waypoint count", () => {
    render(<StatusBar waypointCount={3} />);
    expect(screen.getByTestId("status-bar")).toHaveTextContent("任务点:3");
  });
});
