import { useState } from "react";
import { useTriggerValidation } from "./useTriggerValidation.js";
import { useValidationIssues } from "./useValidationIssues.js";
import { IssueRow } from "./IssueRow.js";
import { useRevisionStore } from "../revision-store/useRevisionStore.js";
import { ApiClientError, describeApiError } from "../api-client/errors.js";

interface ValidationPanelProps {
  sessionId: string;
  token: string;
}

/** 状态徽章文案与颜色。 */
function statusBadge(status: string | undefined): { text: string; color: string } | null {
  if (status === "PASSED") return { text: "通过", color: "#2e7d32" };
  if (status === "BLOCKED") return { text: "阻断", color: "#d32f2f" };
  if (status === "FAILED") return { text: "校验失败", color: "#ef6c00" };
  return null;
}

/**
 * 右侧浮动校验面板:质量摘要(状态徽章 + 阻塞/警告计数)+ 问题列表 + 提交/复检按钮。
 * 校验是只读服务端数据,用 TanStack Query(与 useManifest 同构),不新建 Zustand
 * validation store。currentRunId 是组件本地 state。
 *
 * 模块边界(CLAUDE.md):只读不改判定——只展示问题、定位跳转、发起复检请求,
 * 不本地修改通过/失败结论。
 */
export function ValidationPanel({ sessionId, token }: ValidationPanelProps) {
  const [runId, setRunId] = useState<string | null>(null);
  const [collapsed, setCollapsed] = useState(false);
  const lockState = useRevisionStore((state) => state.lockState);
  const canEdit = lockState === "held";

  const trigger = useTriggerValidation(sessionId, token);
  const { data: run } = trigger;
  const issuesQuery = useValidationIssues(runId, token);

  const status = run?.status;
  const badge = statusBadge(status);
  const issues = issuesQuery.data ?? [];
  const blockingCount = run?.summary?.blockingCount ?? 0;
  const warningCount = run?.summary?.warningCount ?? 0;

  function handleSubmit() {
    trigger.mutate(undefined, {
      onSuccess: (result) => setRunId(result.id),
    });
  }

  const hasResult = run !== undefined;
  // FAILED 态显示"重试"(spec 要求),BLOCKED/PASSED 显示"复检",未提交时"提交校验"。
  const submitLabel = status === "FAILED" ? "重试" : hasResult ? "复检" : "提交校验";

  return (
    <div
      data-testid="validation-panel"
      style={{
        position: "absolute",
        top: "8px",
        right: "8px",
        width: "320px",
        maxHeight: "70vh",
        overflowY: "auto",
        background: "rgba(255,255,255,0.96)",
        border: "1px solid #ccc",
        borderRadius: "6px",
        boxShadow: "0 2px 8px rgba(0,0,0,0.15)",
        zIndex: 10,
      }}
    >
      <div
        style={{ display: "flex", justifyContent: "space-between", padding: "8px", cursor: "pointer" }}
        onClick={() => setCollapsed((c) => !c)}
      >
        <strong>校验</strong>
        <span>{collapsed ? "▸" : "▾"}</span>
      </div>
      {!collapsed && (
        <div style={{ padding: "0 8px 8px" }}>
          <div style={{ marginBottom: "8px" }}>
            <button onClick={handleSubmit} disabled={!canEdit || trigger.isPending}>
              {trigger.isPending ? "校验中…" : submitLabel}
            </button>
            {badge && (
              <span style={{ marginLeft: "8px", color: badge.color, fontWeight: 600 }}>
                {/* 徽章文案单独成 span,便于测试用 getByText("通过") 精确命中 */}
                <span>{badge.text}</span> · 阻塞 {blockingCount} / 警告 {warningCount}
              </span>
            )}
          </div>
          {status === "FAILED" && (
            <div role="alert" style={{ color: "#ef6c00" }}>
              校验失败,请重试
            </div>
          )}
          {/* 网络错误通道:与后端 FAILED 终态不同——这里是 HTTP 失败(断网/5xx/token 过期),
              后端并未返回终态 run。提交校验失败时 run 仍为 undefined,用户看不到反馈,故单独提示。 */}
          {trigger.isError && !run && (
            <div role="alert" style={{ color: "#d32f2f" }}>
              提交校验失败:
              {trigger.error instanceof ApiClientError
                ? describeApiError(trigger.error)
                : "发生未知错误"}
            </div>
          )}
          {/* 问题列表拉取失败:issuesQuery.data ?? [] 兜底为空数组,会导致 BLOCKED 徽章
              显示但列表空白,故单独提示用户列表加载失败。 */}
          {issuesQuery.isError && (
            <div role="alert" style={{ color: "#d32f2f" }}>
              问题列表加载失败:
              {issuesQuery.error instanceof ApiClientError
                ? describeApiError(issuesQuery.error)
                : "发生未知错误"}
            </div>
          )}
          {issues.length > 0 && (
            <ul style={{ listStyle: "none", margin: 0, padding: 0 }}>
              {/* 客户端排序:BLOCKING 排前,WARNING 排后;同 severity 按 code 字母序。
                  使用不可变副本 [...issues] 避免原地 mutate(useValidationIssues 返回的数组)。 */}
              {[...issues]
                .sort((a, b) => {
                  if (a.severity !== b.severity) {
                    return a.severity === "BLOCKING" ? -1 : 1;
                  }
                  return a.code.localeCompare(b.code);
                })
                .map((issue) => (
                  <IssueRow key={issue.id} issue={issue} />
                ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}
