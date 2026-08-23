-- revision_snapshot:草稿的不可变冻结快照(M2-1 ValidationModule)。
--
-- 存整份规范化 JSON 而不是只存哈希:构建阶段(M2-6)必须复用与校验完全相同的
-- 输入。若只存哈希、构建时重新读草稿,"校验通过的内容"与"实际构建的内容"可能
-- 已经不是同一份,哈希链就断了。整份快照是 MapPackage 可追溯性的基础。
--
-- 本表只增不改,没有 UPDATE 路径——任何"修改快照"的需求都是设计错误。
CREATE TABLE revision_snapshot (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    snapshot_hash TEXT NOT NULL,          -- 规范化 JSON 的 sha256(64 位十六进制)
    content TEXT NOT NULL,                -- 规范化 JSON 全文
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 同一草稿的多次快照按时间排列,支撑"最近一次校验用的是哪份快照"这类查询。
CREATE INDEX idx_revision_snapshot_revision ON revision_snapshot (revision_id, created_at DESC);

-- 相同内容的草稿重复提交校验会产生相同 snapshot_hash。这里**不加** UNIQUE 约束:
-- 每次校验都是一次独立的运行记录,允许同一份内容被校验多次(例如规则集版本升级后
-- 重跑)。去重由业务层按需决定,不由 schema 强制。
CREATE INDEX idx_revision_snapshot_hash ON revision_snapshot (snapshot_hash);

-- validation_run:一次校验运行。
--
-- status 语义(两个"失败"必须区分):
--   RUNNING  运行中
--   PASSED   规则跑完,无阻塞项
--   BLOCKED  规则跑完,有阻塞项——这是业务结论,用户去修问题
--   FAILED   校验运行本身出错(Worker 崩溃/超时/快照读取失败)——系统故障,重试即可
CREATE TABLE validation_run (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    snapshot_id UUID NOT NULL REFERENCES revision_snapshot (id),
    rule_set_version TEXT NOT NULL,
    status TEXT NOT NULL,
    summary TEXT,                         -- ValidationSummary 的 JSON,RUNNING 期间为 NULL
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ               -- 仍在 RUNNING 时为 NULL
);

CREATE INDEX idx_validation_run_revision ON validation_run (revision_id, started_at DESC);

-- validation_issue:校验发现的单条问题。
--
-- anchor_x/y/z 是必填的三维锚点(前端相机飞行目标),不是可选装饰:
-- "通道 A 末端与通道 B 起点断开 0.8 米"这类跨对象问题,只有 feature_id 无法定位到
-- 断点,必须有独立锚点坐标。
--
-- feature_id 可空:INPUT-0xx 这类问题不属于任何单个对象。这里**不加**外键约束——
-- 快照是冻结的历史事实,而 semantic_feature 会被后续编辑软删除;加外键会让"删掉
-- 被报错的对象"这个最自然的修复动作反而违反约束。
CREATE TABLE validation_issue (
    id UUID PRIMARY KEY,
    validation_run_id UUID NOT NULL REFERENCES validation_run (id),
    code TEXT NOT NULL,                   -- 规则码,如 TOPO-201
    severity TEXT NOT NULL,               -- BLOCKING / WARNING
    message TEXT NOT NULL,
    feature_id UUID,                      -- 可空,见上方注释
    anchor_x DOUBLE PRECISION NOT NULL,
    anchor_y DOUBLE PRECISION NOT NULL,
    anchor_z DOUBLE PRECISION NOT NULL
);

CREATE INDEX idx_validation_issue_run ON validation_issue (validation_run_id);
