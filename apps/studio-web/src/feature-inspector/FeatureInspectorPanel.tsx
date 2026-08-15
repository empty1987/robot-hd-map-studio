import { useMemo } from "react";
import type { SemanticFeature } from "@hdmap/contracts";
import { useToolStore } from "../editor-tools/toolStore.js";
import {
  buildCreateWaypointOperation,
  buildDeleteFeatureOperation,
  buildUpdateWaypointOperation,
  type WaypointFormValues,
} from "../editor-tools/waypointOperations.js";
import { selectEffectiveFeatures, useRevisionStore } from "../revision-store/useRevisionStore.js";
import { WaypointForm } from "./WaypointForm.js";

interface WaypointGeometry {
  coordinates: [number, number, number];
}

/**
 * 拾取产生待确认的新对象、或选中了一个已有 WAYPOINT 时展示对应属性表单;
 * 两者都没有时不渲染任何内容。子阶段 A 只有 WAYPOINT 一种类型,子阶段 B
 * 在这里按 featureType 分派到不同的表单组件。
 */
export function FeatureInspectorPanel() {
  const draft = useToolStore((state) => state.draft);
  const selectedFeatureId = useToolStore((state) => state.selectedFeatureId);
  const clearDraft = useToolStore((state) => state.clearDraft);
  const setMode = useToolStore((state) => state.setMode);
  const selectFeature = useToolStore((state) => state.selectFeature);

  const enqueueOperation = useRevisionStore((state) => state.enqueueOperation);
  const pendingOperations = useRevisionStore((state) => state.pendingOperations);
  const rawFeatures = useRevisionStore((state) => state.features);
  const revisionId = useRevisionStore((state) => state.revisionId);
  // selectEffectiveFeatures 每次调用都会为受 pendingOperations 影响的对象新建对象
  // 字面量(即使字段值没变,引用也不同),如果把它整个当 Zustand 选择器直接订阅,
  // 每次渲染都会产生"看起来变了"的新数组,导致无限重渲染(React 报 "Maximum update
  // depth exceeded")。这里只订阅真正会变的原始字段(features/pendingOperations/
  // revisionId,三者在 revisionReducers 里没被触碰时都保持同一引用),用 useMemo
  // 收敛到这三者的引用不变时不重新计算,从根源上避免这个问题,而不是靠浅比较兜底。
  const features = useMemo(
    () => selectEffectiveFeatures({ features: rawFeatures, pendingOperations, revisionId }),
    [rawFeatures, pendingOperations, revisionId],
  );

  const selectedFeature: SemanticFeature | null = useMemo(
    () => features.find((f) => f.id === selectedFeatureId && f.featureType === "WAYPOINT") ?? null,
    [features, selectedFeatureId],
  );

  if (draft) {
    return (
      <div data-testid="feature-inspector-panel">
        <WaypointForm
          // key=draft.featureId:确保切换到不同草稿对象时表单以新的 initialValues
          // 重新挂载,不会复用上一个草稿残留的内部 state(见问题 2 修复说明)。
          key={draft.featureId}
          mode="create"
          errorMessage={null}
          onSubmit={(values: WaypointFormValues) => {
            enqueueOperation(
              buildCreateWaypointOperation(crypto.randomUUID(), draft.featureId, draft.position, values),
            );
            clearDraft();
            setMode("select");
            selectFeature(draft.featureId);
          }}
          onCancel={clearDraft}
        />
      </div>
    );
  }

  if (selectedFeature) {
    const geometry = selectedFeature.geometry as unknown as WaypointGeometry;
    const properties = selectedFeature.properties as unknown as Partial<WaypointFormValues>;
    const blockedOp = pendingOperations.find(
      (p) =>
        p.blocked &&
        (p.operation.payload as unknown as { featureId?: string }).featureId === selectedFeature.id,
    );

    return (
      <div data-testid="feature-inspector-panel">
        <WaypointForm
          // key=selectedFeature.id:切换选中对象时强制重新挂载表单,避免 React 复用
          // 同一位置的组件实例导致内部 state(表单值)残留上一个对象的数据被误保存到
          // 新对象上(见问题 2 修复说明)。
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedOp?.errorMessage ?? null}
          onSubmit={(values) => {
            const [x, y, z] = geometry.coordinates;
            enqueueOperation(
              buildUpdateWaypointOperation(crypto.randomUUID(), selectedFeature.id, { x, y, z }, values),
            );
          }}
          onCancel={() => selectFeature(null)}
          onDelete={() => {
            enqueueOperation(buildDeleteFeatureOperation(crypto.randomUUID(), selectedFeature.id));
            selectFeature(null);
          }}
        />
      </div>
    );
  }

  return null;
}
