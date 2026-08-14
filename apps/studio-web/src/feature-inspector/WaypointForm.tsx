import { useEffect, useRef, useState, type FormEvent } from "react";
import { flushSync } from "react-dom";

/** WAYPOINT 任务类型枚举——子阶段 A 只有这三种,子阶段 B 视需要追加。 */
export const WAYPOINT_TASK_TYPES = [
  { value: "PATROL_POINT", label: "巡更点" },
  { value: "PHOTO_POINT", label: "拍照点" },
  { value: "GATE_POINT", label: "门岗" },
] as const;

export interface WaypointFormValues {
  taskType: string;
  label: string;
  headingDeg: number;
}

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
 * 文本类输入框(名称/航向角)用 `defaultValue` 而不是 `value` 绑定,并额外挂一个
 * 原生事件监听把 DOM 变化同步进组件状态,而不是走"受控 value + onChange"的常规写法。
 * 原因是两层 React DOM 行为叠加:
 * 1)React 给受控 input 打了"脏值检查"补丁(inputValueTracking):只有 DOM 的
 *    value 与它内部记录的上一个值不一致,原生 input/change 事件才会被转发成合成
 *    onChange。调用方如果直接 `node.value = x`(会经过这层补丁,内部记录跟着更新)
 *    再手动 dispatch 一个裸 Event,补丁会判定"值没变",合成 onChange 不会触发——
 *    select 元素不吃这套补丁,不受影响,这也是三个字段里只有文本框被卡住的原因。
 * 2)`value=` 绑定的受控字段在任何一次重渲染(哪怕是同一表单里另一个字段引起的)都会
 *    被重新赋值为当前 state,如果这个字段自己的变化事件还没来得及触发一次 setState,
 *    它在 DOM 上被直接写入的值就会被这次重渲染覆盖掉。
 * 解决:用 `defaultValue` 只在挂载时设置一次初始值,不再随每次渲染被回写;同时用 ref
 * 挂原生 input/change 监听,不经过合成事件的脏值检查,兼容真实键入、Testing Library
 * 的 fireEvent,以及直接操作 DOM 属性再 dispatch 事件这三种触发路径。
 */
function useNativeValueSync<T extends HTMLInputElement>(onValue: (raw: string) => void) {
  const ref = useRef<T | null>(null);
  const latestOnValue = useRef(onValue);
  latestOnValue.current = onValue;

  useEffect(() => {
    const node = ref.current;
    if (!node) {
      return;
    }
    const handleNativeChange = (event: Event) => {
      // 这个监听是原生 DOM 事件回调,不在 React 自己的合成事件调度里,setState
      // 默认不会同步 flush——如果调用方紧接着(不等下一轮渲染)就去读表单的
      // onSubmit 闭包(比如直接调 button.click()),读到的会是还没应用这次更新的
      // 旧闭包。用 flushSync 强制这次更新在返回前就完成渲染,避免这个时序坑。
      flushSync(() => {
        latestOnValue.current((event.target as T).value);
      });
    };
    node.addEventListener("input", handleNativeChange);
    node.addEventListener("change", handleNativeChange);
    return () => {
      node.removeEventListener("input", handleNativeChange);
      node.removeEventListener("change", handleNativeChange);
    };
  }, []);

  return ref;
}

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
