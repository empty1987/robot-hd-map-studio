import { useState, type FormEvent } from "react";
import { WAYPOINT_TASK_TYPES, type WaypointFormValues } from "../editor-tools/waypointOperations.js";
import { useNativeValueSync } from "./useNativeValueSync.js";

interface WaypointFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<WaypointFormValues>;
  /** 提交失败(FEATURE_VALIDATION_ERROR/FEATURE_CONFLICT 等)时展示,不清空用户输入。 */
  errorMessage: string | null;
  onSubmit: (values: WaypointFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

const DEFAULT_VALUES: WaypointFormValues = { taskType: "", label: "", headingDeg: 0 };

/**
 * WAYPOINT 属性表单:taskType(枚举下拉)/label(文本)/headingDeg(数值)。
 * 表单值是组件内部状态,不受父组件的提交结果驱动重置——服务端校验失败时
 * (errorMessage 非空)必须保留用户已经填写的内容,不能替用户清空重填。
 */
export function WaypointForm({
  mode,
  initialValues,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
}: WaypointFormProps) {
  const [values, setValues] = useState<WaypointFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  const labelRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, label: raw })),
  );
  const headingDegRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, headingDeg: Number(raw) })),
  );

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!values.taskType || !values.label.trim() || !Number.isFinite(values.headingDeg)) {
      setValidationError("请填写任务类型、名称与航向角");
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <form data-testid="waypoint-form" onSubmit={handleSubmit}>
      <label>
        任务类型
        <select
          value={values.taskType}
          onChange={(event) => setValues((v) => ({ ...v, taskType: event.target.value }))}
        >
          <option value="">请选择</option>
          {WAYPOINT_TASK_TYPES.map((t) => (
            <option key={t.value} value={t.value}>
              {t.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        名称
        <input ref={labelRef} defaultValue={values.label} />
      </label>
      <label>
        航向角(度)
        <input ref={headingDegRef} type="number" defaultValue={values.headingDeg} />
      </label>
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
