-- deployment_job:一次发布工单。绑定唯一 MapPackage + 唯一回滚源。
-- 状态机(对齐蓝图枚举):CREATED → DEPLOYING → {DELIVERED | ROLLBACK_REQUESTED → FAILED}
--   CREATED:            工单已创建,尚未触发 release-agent
--   DEPLOYING:           已 trigger release-agent,等待回执或超时
--   DELIVERED:           release-agent 返回成功,候选包成为新稳定包(成功终态)
--   ROLLBACK_REQUESTED:  加载失败/超时,回滚进行中(中间态)
--   FAILED:              回滚完成,已恢复上一稳定包(失败终态)
CREATE TABLE deployment_job (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    map_session_id UUID NOT NULL REFERENCES map_session (id),
    status TEXT NOT NULL,
    previous_stable_package_id UUID REFERENCES map_package (id),
    current_stable_package_id UUID REFERENCES map_package (id),
    result TEXT,
    receipt_payload TEXT,
    triggered_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_deployment_job_map_package UNIQUE (map_package_id),
    CONSTRAINT chk_deployment_job_stable_packages CHECK (
        -- 用 IS NOT DISTINCT FROM 而非 =:PG 三值逻辑下 NULL = uuid 为 NULL,
        -- 会让 DELIVERED+NULL(current) 漏过 CHECK(NULL 不触发拒绝)。
        -- IS NOT DISTINCT FROM 把 NULL 比较折叠为确定的 TRUE/FALSE,锁死状态机不变量。
        (status = 'DELIVERED' AND current_stable_package_id IS NOT DISTINCT FROM map_package_id)
        OR (status IN ('CREATED','DEPLOYING','ROLLBACK_REQUESTED') AND current_stable_package_id IS NULL)
        OR (status = 'FAILED' AND (current_stable_package_id IS NOT DISTINCT FROM previous_stable_package_id
                                   OR (previous_stable_package_id IS NULL AND current_stable_package_id IS NULL)))
    )
);

CREATE INDEX idx_deployment_job_status_triggered ON deployment_job (status, triggered_at)
    WHERE status = 'DEPLOYING';
