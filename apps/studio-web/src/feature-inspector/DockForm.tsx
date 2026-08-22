import { useState, type FormEvent } from "react";
import { DOCK_TYPES, type DockFormValues } from "../editor-tools/dockOperations.js";
import { useNativeValueSync } from "./useNativeValueSync.js";
import { FeatureFormShell } from "./FeatureFormShell.js";

interface DockFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<DockFormValues>;
  errorMessage: string | null;
  onSubmit: (values: DockFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

const DEFAULT_VALUES: DockFormValues = {
  dockType: "",
  headingDeg: 0,
  clearanceMeters: 1.5,
  isLocalizationAnchor: false,
};

/**
 * DOCK 属性表单:dockType(枚举下拉)/headingDeg/clearanceMeters(数值输入)/
 * isLocalizationAnchor(复选框,ADR-0001 第 4 节)。是否合法(比如是否已存在
 * 另一个定位锚点)是 M2 BIZ-3xx 门禁职责,本表单不做任何跨对象校验,勾选框
 * 不因 dockType !== "CHARGING" 被禁用。
 */
export function DockForm({
  mode,
  initialValues,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
}: DockFormProps) {
  const [values, setValues] = useState<DockFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);

  const headingDegRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, headingDeg: Number(raw) })),
  );
  const clearanceRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, clearanceMeters: Number(raw) })),
  );

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const clearanceValid = Number.isFinite(values.clearanceMeters) && values.clearanceMeters > 0;
    if (!values.dockType || !Number.isFinite(values.headingDeg) || !clearanceValid) {
      setValidationError("请选择停靠点类型,并填写航向角与大于 0 的安全距离");
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <FeatureFormShell
      testId="dock-form"
      mode={mode}
      validationError={validationError}
      errorMessage={errorMessage}
      onSubmit={handleSubmit}
      onCancel={onCancel}
      onDelete={onDelete}
    >
      <label>
        类型
        <select
          value={values.dockType}
          onChange={(event) => setValues((v) => ({ ...v, dockType: event.target.value }))}
        >
          <option value="">请选择</option>
          {DOCK_TYPES.map((d) => (
            <option key={d.value} value={d.value}>
              {d.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        航向角(度)
        <input ref={headingDegRef} type="number" defaultValue={values.headingDeg} />
      </label>
      <label>
        安全距离(米)
        <input ref={clearanceRef} type="number" defaultValue={values.clearanceMeters} />
      </label>
      <label>
        定位锚点
        <input
          type="checkbox"
          checked={values.isLocalizationAnchor}
          onChange={(event) =>
            setValues((v) => ({ ...v, isLocalizationAnchor: event.target.checked }))
          }
        />
      </label>
    </FeatureFormShell>
  );
}
