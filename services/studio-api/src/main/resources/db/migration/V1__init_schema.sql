-- M0 初始 schema:map_project / point_cloud_asset / map_session 三表
-- 列名是后续 Repository 编写时的固定契约,改动需同步 contracts。
-- 依赖 PostGIS(地理空间)与 pgcrypto(gen_random_uuid)扩展。

CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE map_project (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id TEXT NOT NULL,
    robot_model TEXT NOT NULL,
    srid INTEGER NOT NULL,
    origin_x DOUBLE PRECISION NOT NULL,
    origin_y DOUBLE PRECISION NOT NULL,
    origin_z DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_map_project_site_id ON map_project (site_id);

CREATE TABLE point_cloud_asset (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    sha256 CHAR(64) NOT NULL,
    raw_uri TEXT NOT NULL,
    manifest_uri TEXT,
    srid INTEGER NOT NULL,
    origin_x DOUBLE PRECISION NOT NULL,
    origin_y DOUBLE PRECISION NOT NULL,
    origin_z DOUBLE PRECISION NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_point_cloud_asset_sha256 UNIQUE (sha256)
);

CREATE TABLE map_session (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id UUID NOT NULL REFERENCES map_project (id),
    point_cloud_asset_id UUID REFERENCES point_cloud_asset (id),
    status TEXT NOT NULL DEFAULT 'ASSET_INGESTED'
        CHECK (status IN (
            'ASSET_INGESTED', 'EDITING', 'VALIDATING', 'READY_FOR_APPROVAL',
            'APPROVED', 'DEPLOYING', 'DELIVERED', 'FAILED', 'ROLLBACK_REQUESTED'
        )),
    created_by TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_map_session_project_status ON map_session (project_id, status);
