-- semantic_feature:单表多态,覆盖蓝图 4.2 五类语义对象(通道/区域/任务点/停靠点/设施)。
-- feature_type 是一级判别列;每类对象内部的具体子类型(如 zoneType=禁行区/限速区)
-- 放在 properties JSON 里,不再拆分二级判别列——子类型枚举值的增减只影响 Java 校验器,
-- 不动 schema。
--
-- geometry/properties 用 TEXT 存 GeoJSON/自由格式 JSON,不用 PostGIS geometry 列或
-- JSONB——与 edit_operation.payload 同一思路,M1-2 不需要真正的空间查询能力
-- (ST_Intersects 等属于 M2 ValidationModule 的需求)。
CREATE TABLE semantic_feature (
    id UUID PRIMARY KEY,                    -- 客户端生成(创建操作的 featureId)
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    feature_type TEXT NOT NULL,             -- CHANNEL / ZONE / WAYPOINT / DOCK / FACILITY
    geometry TEXT NOT NULL,
    properties TEXT NOT NULL,
    -- 创建该行的 operationId,仅用于区分 CREATE_FEATURE 的"真重试"
    -- (同一 operationId 再次提交,静默成功)与"ID 冲突"(不同 operationId
    -- 复用同一 featureId,拒绝)——不是通用审计字段,完整审计轨迹在 edit_operation。
    created_by_operation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ                  -- 软删除标记,NULL 表示存活
);

CREATE INDEX idx_semantic_feature_revision_alive
    ON semantic_feature (revision_id)
    WHERE deleted_at IS NULL;

-- feature_relation:关系域(连通/归属/规则/任务关联)。
CREATE TABLE feature_relation (
    id UUID PRIMARY KEY,                    -- 客户端生成(relationId)
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    relation_type TEXT NOT NULL,            -- CONNECTS / BELONGS_TO / APPLIES_RULE / ASSOCIATED_TASK
    from_feature_id UUID NOT NULL REFERENCES semantic_feature (id),
    to_feature_id UUID NOT NULL REFERENCES semantic_feature (id),
    created_by_operation_id UUID NOT NULL,  -- 同上,仅用于 CREATE_RELATION 的重试/冲突判定
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);

CREATE INDEX idx_feature_relation_revision_alive
    ON feature_relation (revision_id)
    WHERE deleted_at IS NULL;

-- 支撑 DELETE_FEATURE 级联软删除时查找引用该对象的存活关系。
CREATE INDEX idx_feature_relation_from_feature ON feature_relation (from_feature_id);
CREATE INDEX idx_feature_relation_to_feature ON feature_relation (to_feature_id);
