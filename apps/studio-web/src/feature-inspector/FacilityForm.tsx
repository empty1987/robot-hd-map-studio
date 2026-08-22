import { useState, type FormEvent } from "react";
import { FACILITY_TYPES, RISK_LEVELS, type FacilityFormValues } from "../editor-tools/facilityOperations.js";
import { FeatureFormShell } from "./FeatureFormShell.js";

interface FacilityFormProps {
  mode: "create" | "edit";
  initialValues?: Partial<FacilityFormValues>;
  errorMessage: string | null;
  onSubmit: (values: FacilityFormValues) => void;
  onCancel: () => void;
  onDelete?: () => void;
}

const DEFAULT_VALUES: FacilityFormValues = {
  facilityType: "",
  riskLevel: "LOW",
};

/** FACILITY 属性表单:facilityType/riskLevel 两个枚举下拉。无跨对象校验(M2 职责)。 */
export function FacilityForm({ mode, initialValues, errorMessage, onSubmit, onCancel, onDelete }: FacilityFormProps) {
  const [values, setValues] = useState<FacilityFormValues>({ ...DEFAULT_VALUES, ...initialValues });
  const [validationError, setValidationError] = useState<string | null>(null);

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!values.facilityType) {
      setValidationError("请选择设施类型");
      return;
    }
    setValidationError(null);
    onSubmit(values);
  }

  return (
    <FeatureFormShell
      testId="facility-form"
      mode={mode}
      validationError={validationError}
      errorMessage={errorMessage}
      onSubmit={handleSubmit}
      onCancel={onCancel}
      onDelete={onDelete}
    >
      <label>
        类型
        <select value={values.facilityType} onChange={(e) => setValues((v) => ({ ...v, facilityType: e.target.value }))}>
          <option value="">请选择</option>
          {FACILITY_TYPES.map((t) => (
            <option key={t.value} value={t.value}>{t.label}</option>
          ))}
        </select>
      </label>
      <label>
        风险等级
        <select value={values.riskLevel} onChange={(e) => setValues((v) => ({ ...v, riskLevel: e.target.value }))}>
          {RISK_LEVELS.map((r) => (
            <option key={r.value} value={r.value}>{r.label}</option>
          ))}
        </select>
      </label>
    </FeatureFormShell>
  );
}
