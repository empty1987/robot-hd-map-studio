-- map_revision: 一个会话对应一个活跃草稿(MVP 不支持分支/多草稿并存)。
-- version 是单调递增版本号,充当乐观并发的 ETag;lock_* 三列共同表示当前锁状态,
-- 未持有锁时三列均为 NULL。
CREATE TABLE map_revision (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id UUID NOT NULL REFERENCES map_session (id),
    version BIGINT NOT NULL DEFAULT 0,
    lock_token UUID,
    lock_holder_subject TEXT,
    lock_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (session_id)
);

-- edit_operation: 追加写的操作日志。id 是客户端生成的 operationId,天然充当
-- 幂等去重键(同一 id 只会被插入一次)。type/payload 原样存储,RevisionModule
-- 不解析其内容——语义由 M1-2 的 FeatureModule 定义。
CREATE TABLE edit_operation (
    id UUID PRIMARY KEY,
    revision_id UUID NOT NULL REFERENCES map_revision (id),
    sequence BIGINT NOT NULL,
    type TEXT NOT NULL,
    -- 用 TEXT 而不是 JSONB: Spring Data JDBC 没有内置的 JSONB 类型转换,
    -- 引入自定义 Converter 对 M1 阶段"整存整取、不查询 JSON 内部字段"的
    -- 需求是不必要的复杂度(YAGNI)。写入前由 RevisionService 用 Jackson
    -- 序列化成字符串。
    payload TEXT NOT NULL,
    actor_subject TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 同一草稿内 sequence 必须唯一:sequence 由服务端"查当前最大值 +1"算出,
    -- 万一并发保护失效(事务/行锁被误删),这个约束会让顺序错乱**响亮失败**,
    -- 而不是静默写出两条同序号的操作把操作日志顺序搞坏。
    UNIQUE (revision_id, sequence)
);

CREATE INDEX idx_edit_operation_revision_sequence
    ON edit_operation (revision_id, sequence);
