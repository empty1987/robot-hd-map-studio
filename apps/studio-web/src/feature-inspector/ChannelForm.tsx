import { useState, type FormEvent } from "react";
import { flushSync } from "react-dom";
import { CHANNEL_DIRECTIONS, type ChannelFormValues } from "../editor-tools/channelOperations.js";
import { useNativeValueSync } from "./useNativeValueSync.js";

interface ChannelFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<ChannelFormValues>;
  /** 提交失败(FEATURE_VALIDATION_ERROR/FEATURE_CONFLICT 等)时展示,不清空用户输入。 */
  errorMessage: string | null;
  onSubmit: (values: ChannelFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

/** 宽度/限速给合理默认值而不是留空,减少必填项对工程师的打断,
 * 与 WaypointForm 的 headingDeg 默认 0 同一约定。 */
const DEFAULT_VALUES: ChannelFormValues = {
  direction: "",
  widthMeters: 2,
  speedLimitKph: 5,
  enabled: true,
};

/**
 * CHANNEL 属性表单:direction(枚举下拉)/widthMeters/speedLimitKph(数值输入,
 * 复用 WaypointForm 已验证过的 useNativeValueSync 补丁)/enabled(复选框)。
 * 不提供坐标编辑——锚点级编辑(插入/删除/拖动折线中间顶点)推到后续切片
 * (见 M1-3B 设计规格"范围边界")。
 */
export function ChannelForm({
  mode,
  initialValues,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
}: ChannelFormProps) {
  const [values, setValues] = useState<ChannelFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  const widthRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, widthMeters: Number(raw) })),
  );
  const speedRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, speedLimitKph: Number(raw) })),
  );

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const widthValid = Number.isFinite(values.widthMeters) && values.widthMeters > 0;
    const speedValid = Number.isFinite(values.speedLimitKph) && values.speedLimitKph > 0;
    if (!values.direction || !widthValid || !speedValid) {
      flushSync(() => {
        setValidationError("请选择方向");
      });
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <form data-testid="channel-form" onSubmit={handleSubmit}>
      <label>
        方向
        <select
          value={values.direction}
          onChange={(event) => setValues((v) => ({ ...v, direction: event.target.value }))}
        >
          <option value="">请选择</option>
          {CHANNEL_DIRECTIONS.map((d) => (
            <option key={d.value} value={d.value}>
              {d.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        宽度(米)
        <input ref={widthRef} type="number" defaultValue={values.widthMeters} />
      </label>
      <label>
        限速(km/h)
        <input ref={speedRef} type="number" defaultValue={values.speedLimitKph} />
      </label>
      <label>
        启用
        <input
          type="checkbox"
          checked={values.enabled}
          onChange={(event) => setValues((v) => ({ ...v, enabled: event.target.checked }))}
        />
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
            <button type="button" onClick={() => flushSync(() => setConfirmingDelete(false))}>
              取消
            </button>
          </span>
        ) : (
          <button type="button" onClick={() => flushSync(() => setConfirmingDelete(true))}>
            删除
          </button>
        )
      ) : null}
    </form>
  );
}
