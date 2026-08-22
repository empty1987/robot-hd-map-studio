import { useMemo } from "react";
import type { SemanticFeature } from "@hdmap/contracts";
import { useToolStore } from "../editor-tools/toolStore.js";
import {
  buildCreateWaypointOperation,
  buildDeleteFeatureOperation,
  buildUpdateWaypointOperation,
  type WaypointFormValues,
} from "../editor-tools/waypointOperations.js";
import {
  buildCreateChannelOperation,
  buildUpdateChannelOperation,
  type ChannelFormValues,
} from "../editor-tools/channelOperations.js";
import { selectEffectiveFeatures, useRevisionStore } from "../revision-store/useRevisionStore.js";
import { WaypointForm } from "./WaypointForm.js";
import { ChannelForm } from "./ChannelForm.js";
import {
  buildCreateDockOperation,
  buildUpdateDockOperation,
  type DockFormValues,
} from "../editor-tools/dockOperations.js";
import { DockForm } from "./DockForm.js";
import {
  buildCreateFacilityOperation,
  buildUpdateFacilityOperation,
  type FacilityFormValues,
} from "../editor-tools/facilityOperations.js";
import { FacilityForm } from "./FacilityForm.js";
import {
  buildCreateZoneOperation,
  buildUpdateZoneOperation,
  type ZoneFormValues,
} from "../editor-tools/zoneOperations.js";
import { ZoneForm } from "./ZoneForm.js";

interface WaypointGeometry {
  coordinates: [number, number, number];
}

interface ChannelGeometry {
  coordinates: [number, number, number][];
}

interface DockGeometry {
  coordinates: [number, number, number];
}

interface FacilityGeometry {
  coordinates: [number, number, number][];
}

/**
 * Polygon 几何:coordinates 是"环的数组",coordinates[0] 为外环
 * (已闭合的 [x,y,z] 三元组数组,首尾坐标相同)。
 */
interface ZoneGeometry {
  coordinates: [number, number, number][][];
}

/**
 * 拾取/绘制产生待确认的新对象、或选中了一个已有对象时展示对应属性表单;两者都
 * 没有时不渲染任何内容。按 draft.featureType / selectedFeature.featureType 分派到
 * 对应的表单组件——ZONE/DOCK/FACILITY(后续切片)在这里追加各自的分支,不改变
 * 整体结构(见 M1-3B 设计规格"交给后续切片的契约")。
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
  // 字面量,不能直接当 Zustand 选择器订阅(会导致无限重渲染)——只订阅原始字段,
  // 用 useMemo 收敛引用稳定性,与子阶段 A 保持一致的修复模式。
  const features = useMemo(
    () => selectEffectiveFeatures({ features: rawFeatures, pendingOperations, revisionId }),
    [rawFeatures, pendingOperations, revisionId],
  );

  const selectedFeature: SemanticFeature | null = useMemo(
    () => features.find((f) => f.id === selectedFeatureId) ?? null,
    [features, selectedFeatureId],
  );

  function blockedErrorFor(featureId: string): string | null {
    const blockedOp = pendingOperations.find(
      (p) =>
        p.blocked &&
        (p.operation.payload as unknown as { featureId?: string }).featureId === featureId,
    );
    return blockedOp?.errorMessage ?? null;
  }

  if (draft?.featureType === "WAYPOINT") {
    return (
      <div data-testid="feature-inspector-panel">
        <WaypointForm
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

  if (draft?.featureType === "CHANNEL") {
    return (
      <div data-testid="feature-inspector-panel">
        <ChannelForm
          key={draft.featureId}
          mode="create"
          errorMessage={null}
          onSubmit={(values: ChannelFormValues) => {
            enqueueOperation(
              buildCreateChannelOperation(crypto.randomUUID(), draft.featureId, draft.points, values),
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

  if (draft?.featureType === "DOCK") {
    return (
      <div data-testid="feature-inspector-panel">
        <DockForm
          key={draft.featureId}
          mode="create"
          errorMessage={null}
          onSubmit={(values: DockFormValues) => {
            enqueueOperation(
              buildCreateDockOperation(crypto.randomUUID(), draft.featureId, draft.position, values),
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

  if (draft?.featureType === "FACILITY") {
    return (
      <div data-testid="feature-inspector-panel">
        <FacilityForm
          key={draft.featureId}
          mode="create"
          errorMessage={null}
          onSubmit={(values: FacilityFormValues) => {
            enqueueOperation(
              buildCreateFacilityOperation(crypto.randomUUID(), draft.featureId, draft.points, values),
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

  if (draft?.featureType === "ZONE") {
    return (
      <div data-testid="feature-inspector-panel">
        <ZoneForm
          key={draft.featureId}
          mode="create"
          errorMessage={null}
          onSubmit={(values: ZoneFormValues) => {
            enqueueOperation(
              buildCreateZoneOperation(crypto.randomUUID(), draft.featureId, draft.points, values),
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

  if (selectedFeature?.featureType === "WAYPOINT") {
    const geometry = selectedFeature.geometry as unknown as WaypointGeometry;
    const properties = selectedFeature.properties as unknown as Partial<WaypointFormValues>;
    return (
      <div data-testid="feature-inspector-panel">
        <WaypointForm
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedErrorFor(selectedFeature.id)}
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

  if (selectedFeature?.featureType === "CHANNEL") {
    const geometry = selectedFeature.geometry as unknown as ChannelGeometry;
    const properties = selectedFeature.properties as unknown as Partial<ChannelFormValues>;
    return (
      <div data-testid="feature-inspector-panel">
        <ChannelForm
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedErrorFor(selectedFeature.id)}
          onSubmit={(values) => {
            const points = geometry.coordinates.map(([x, y, z]) => ({ x, y, z }));
            enqueueOperation(
              buildUpdateChannelOperation(crypto.randomUUID(), selectedFeature.id, points, values),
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

  if (selectedFeature?.featureType === "DOCK") {
    const geometry = selectedFeature.geometry as unknown as DockGeometry;
    const properties = selectedFeature.properties as unknown as Partial<DockFormValues>;
    return (
      <div data-testid="feature-inspector-panel">
        <DockForm
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedErrorFor(selectedFeature.id)}
          onSubmit={(values) => {
            const [x, y, z] = geometry.coordinates;
            enqueueOperation(
              buildUpdateDockOperation(crypto.randomUUID(), selectedFeature.id, { x, y, z }, values),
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

  if (selectedFeature?.featureType === "FACILITY") {
    const geometry = selectedFeature.geometry as unknown as FacilityGeometry;
    const properties = selectedFeature.properties as unknown as Partial<FacilityFormValues>;
    return (
      <div data-testid="feature-inspector-panel">
        <FacilityForm
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedErrorFor(selectedFeature.id)}
          onSubmit={(values) => {
            const points = geometry.coordinates.map(([x, y, z]) => ({ x, y, z }));
            enqueueOperation(
              buildUpdateFacilityOperation(crypto.randomUUID(), selectedFeature.id, points, values),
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

  if (selectedFeature?.featureType === "ZONE") {
    const geometry = selectedFeature.geometry as unknown as ZoneGeometry;
    const properties = selectedFeature.properties as unknown as Partial<ZoneFormValues>;
    return (
      <div data-testid="feature-inspector-panel">
        <ZoneForm
          key={selectedFeature.id}
          mode="edit"
          initialValues={properties}
          errorMessage={blockedErrorFor(selectedFeature.id)}
          onSubmit={(values) => {
            // 存档的 ZONE geometry 外环本就闭合(创建时已闭合),update 时原样取 coordinates[0]
            const points = geometry.coordinates[0].map(([x, y, z]) => ({ x, y, z }));
            enqueueOperation(
              buildUpdateZoneOperation(crypto.randomUUID(), selectedFeature.id, points, values),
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
