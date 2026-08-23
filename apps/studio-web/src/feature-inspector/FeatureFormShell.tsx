import { useState, type FormEvent, type ReactNode } from "react";

interface FeatureFormShellProps {
  /** 挂到最外层 <form> 的 data-testid,各对象类型表单各自固定
   * (如 "waypoint-form"/"channel-form"/"dock-form")。 */
  testId: string;
  mode: "create" | "edit";
  /** 字段级校验错误(表单内部状态,提交时算出)。 */
  validationError: string | null;
  /** 服务端返回的错误(FEATURE_VALIDATION_ERROR/FEATURE_CONFLICT 等),不清空用户输入。 */
  errorMessage: string | null;
  onSubmit: (event: FormEvent) => void;
  onCancel: () => void;
  onDelete?: () => void;
  /** 各对象类型自己的字段输入(select/input/checkbox),由调用方渲染。 */
  children: ReactNode;
}

/**
 * 三种对象表单(WaypointForm/ChannelForm/DockForm)共享的外壳:提交/取消按钮、
 * 两条 role="alert"(字段校验错误 + 服务端错误)、编辑模式下的二次确认删除区块。
 * 从 M1-3B 第二片(DOCK,第三个同构表单)提取——第一片整分支评审已经指出这段
 * 结构在 WaypointForm/ChannelForm 里约 90% 重复,三份是"重复已经是事实、不是
 * 推测"的临界点,不早提取。字段本身(select/input/checkbox 的具体内容)差异
 * 较大,不纳入这个外壳,由 children 承载。
 */
export function FeatureFormShell({
  testId,
  mode,
  validationError,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
  children,
}: FeatureFormShellProps) {
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  return (
    <form data-testid={testId} onSubmit={onSubmit}>
      {children}
      {validationError ? <div role="alert">{validationError}</div> : null}
      {errorMessage ? <div role="alert">{errorMessage}</div> : null}
      <button type="submit">{mode === "create" ? "确认创建" : "保存"}</button>
      <button type="button" onClick={onCancel}>
        取消
      </button>
      {mode === "edit" && onDelete ? (
        confirmingDelete ? (
          <span>
            确认删除?
            <button type="button" onClick={onDelete}>
              确认
            </button>
            <button type="button" onClick={() => setConfirmingDelete(false)}>
              取消
            </button>
          </span>
        ) : (
          <button type="button" onClick={() => setConfirmingDelete(true)}>
            删除
          </button>
        )
      ) : null}
    </form>
  );
}
