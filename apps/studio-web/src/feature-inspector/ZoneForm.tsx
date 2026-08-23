import { useState, type FormEvent } from "react";
import { ZONE_TYPES, type ZoneFormValues } from "../editor-tools/zoneOperations.js";
import { useNativeValueSync } from "./useNativeValueSync.js";
import { FeatureFormShell } from "./FeatureFormShell.js";

interface ZoneFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<ZoneFormValues>;
  errorMessage: string | null;
  onSubmit: (values: ZoneFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

const DEFAULT_VALUES: ZoneFormValues = {
  zoneType: "",
  enabled: true,
  speedLimitKph: null,
};

/**
 * ZONE 属性表单:zoneType(枚举下拉)/enabled(复选框)/speedLimitKph(可选数字输入)。
 * zoneType 与 enabled 走受控;speedLimitKph 为可选数值输入,用 useNativeValueSync
 * 绕开 React 受控 input 的脏值检查补丁(详见 useNativeValueSync 注释),留空为 null。
 * 是否与相邻通道冲突等跨对象校验是 M2 门禁职责,本表单只做必填校验。
 */
export function ZoneForm({
  mode,
  initialValues,
  errorMessage,
  onSubmit,
  onCancel,
  onDelete,
}: ZoneFormProps) {
  const [values, setValues] = useState<ZoneFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);

  const speedLimitRef = useNativeValueSync<HTMLInputElement>((raw) =>
    setValues((v) => ({ ...v, speedLimitKph: raw === "" ? null : Number(raw) })),
  );

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!values.zoneType) {
      setValidationError("请选择区域类型");
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <FeatureFormShell
      testId="zone-form"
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
          value={values.zoneType}
          onChange={(event) => setValues((v) => ({ ...v, zoneType: event.target.value }))}
        >
          <option value="">请选择</option>
          {ZONE_TYPES.map((z) => (
            <option key={z.value} value={z.value}>
              {z.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        启用
        <input
          type="checkbox"
          checked={values.enabled}
          onChange={(event) => setValues((v) => ({ ...v, enabled: event.target.checked }))}
        />
      </label>
      <label>
        限速(km/h)
        <input ref={speedLimitRef} type="number" defaultValue={values.speedLimitKph ?? ""} />
      </label>
    </FeatureFormShell>
  );
}
