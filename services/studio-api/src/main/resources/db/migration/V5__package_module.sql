-- map_package:一次构建产出的候选包(未签名,签名/审批见 M3)。
--
-- status 语义(仅两态,与 validation_run 的四态不同):
--   READY   构建成功,osm_object_key/lanelet2_sha256 非空
--   FAILED  map-worker 返回非空 issues(LL2-4xx 业务失败),osm_object_key/lanelet2_sha256 为 NULL
-- 系统故障(map-worker 不可达/超时/5xx)不落此表——PackageService 直接向上抛异常,
-- 允许调用方重试;幂等检查(下方唯一索引)天然覆盖这种重试场景。
CREATE TABLE map_package (
    id UUID PRIMARY KEY,
    validation_run_id UUID NOT NULL REFERENCES validation_run (id),
    revision_id UUID NOT NULL REFERENCES map_revision (id),        -- 冗余存,避免每次查询 join validation_run
    point_cloud_asset_id UUID NOT NULL REFERENCES point_cloud_asset (id),
    status TEXT NOT NULL,
    osm_object_key TEXT,                  -- s3://lanelet2/{runId}/{snapId}.osm,FAILED 时 NULL
    lanelet2_sha256 TEXT,                 -- FAILED 时 NULL
    point_cloud_sha256 TEXT NOT NULL,     -- 从 PointCloudAsset 复制,构建时刻快照值,哈希链一环
    rule_set_version TEXT NOT NULL,       -- 从 ValidationRun 复制,避免 join
    issues_json TEXT,                     -- LL2-4xx issue 列表 JSON(TEXT 列,同 V4 既有约定,非 JSONB);READY 时为 NULL
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 幂等约束核心:一个 ValidationRun 最多一条候选包记录。
-- 重复构建请求先查这条唯一索引命中的行直接返回,不重新调 map-worker。
CREATE UNIQUE INDEX idx_map_package_validation_run ON map_package (validation_run_id);
