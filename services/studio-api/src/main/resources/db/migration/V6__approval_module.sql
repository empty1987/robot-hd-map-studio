-- map_approval:对候选包的审批决议(追加式日志)。
--
-- 追加式而非覆盖式:改判(拒绝后再批准)不删除历史行,而是把旧行置
-- superseded=true 并插入新行。审计能完整看到"先拒后批、谁改的判、
-- 拒绝理由是什么";同时改判无需重跑 validate/build。
--
-- 签名只在 APPROVED 时产生:蓝图 8.3 的清单语义是"发布授权",
-- 拒绝不产生授权,故 manifest_json/signature 为 NULL(CHECK 约束锁死)。
CREATE TABLE map_approval (
    id UUID PRIMARY KEY,
    map_package_id UUID NOT NULL REFERENCES map_package (id),
    decision TEXT NOT NULL,                       -- APPROVED | REJECTED
    decided_by TEXT NOT NULL,                     -- 决议人身份(JWT subject),与 map_session.created_by 同为 TEXT
    decided_at TIMESTAMPTZ NOT NULL,
    reason TEXT,                                  -- REJECTED 必填,APPROVED 必空
    manifest_json TEXT,                           -- 被签名的规范化 manifest 原文(UTF-8);REJECTED 时 NULL
    signature TEXT,                               -- Ed25519 base64(64 字节签名);REJECTED 时 NULL
    signing_key_id TEXT,                          -- 签名密钥标识,供轮换后定位验签公钥;REJECTED 时 NULL
    superseded BOOLEAN NOT NULL DEFAULT false,    -- 被后续决议取代
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_map_approval_decision CHECK (
        (decision = 'APPROVED'
             AND manifest_json IS NOT NULL AND signature IS NOT NULL
             AND signing_key_id IS NOT NULL AND reason IS NULL)
     OR (decision = 'REJECTED'
             AND manifest_json IS NULL AND signature IS NULL
             AND signing_key_id IS NULL AND reason IS NOT NULL)
    )
);

-- 并发安全核心:数据库保证任何时刻一个包最多一条生效决议。
-- 两个 DEPLOYMENT_MANAGER 同时审批时,后到者撞此索引失败,由 ApprovalService 转为幂等返回。
CREATE UNIQUE INDEX idx_map_approval_effective
    ON map_approval (map_package_id) WHERE superseded = false;

-- 历史查询与审计
CREATE INDEX idx_map_approval_package_history
    ON map_approval (map_package_id, decided_at DESC);
