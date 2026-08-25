import type { ValidationIssue } from "@hdmap/contracts";
import { useCameraCommandStore } from "../scene-renderer/useCameraCommandStore.js";

interface IssueRowProps {
  issue: ValidationIssue;
}

/**
 * 单条校验问题行:严重度图标 + code + message,点击触发相机聚焦到锚点。
 * featureId 非空时同时高亮对象(由 SceneCanvas 消费命令时 selectFeature)。
 */
export function IssueRow({ issue }: IssueRowProps) {
  const focusOn = useCameraCommandStore((state) => state.focusOn);
  const isBlocking = issue.severity === "BLOCKING";

  return (
    <li
      data-testid="issue-row"
      style={{
        display: "flex",
        alignItems: "center",
        gap: "8px",
        padding: "6px 8px",
        cursor: "pointer",
        borderBottom: "1px solid #e0e0e0",
      }}
      onClick={() => focusOn(issue.anchor, issue.featureId ?? null)}
    >
      <span aria-label={isBlocking ? "阻塞" : "警告"} style={{ color: isBlocking ? "#d32f2f" : "#f9a825" }}>
        {isBlocking ? "⛔" : "⚠"}
      </span>
      <span style={{ fontWeight: 600, minWidth: "72px" }}>{issue.code}</span>
      <span>{issue.message}</span>
    </li>
  );
}
