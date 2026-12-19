-- ============================================================
-- V16 群聊可靠投递补强：clientId 幂等去重 + 会话内 seq 序号
-- 适用库：training_eval（MySQL 8）
-- 说明：可重复执行；为 chat_message 增加幂等锚点 client_id 与会话内单调序号 seq。
--   1. client_id：客户端生成，同一群同一 client_id 只落一次，重复消息只补回执、不重复投递；
--   2. seq：服务端按群用 Redis INCR 发号，前端按 seq 排序/去重/补洞，不依赖客户端时间戳。
-- ============================================================

-- 1. 幂等锚点：客户端唯一标识（老数据为 NULL，唯一索引对多行 NULL 不冲突）
ALTER TABLE chat_message
    ADD COLUMN client_id VARCHAR(64) NULL COMMENT '客户端幂等ID' AFTER sender_name;

-- 2. 会话内单调序号：同群内严格递增
ALTER TABLE chat_message
    ADD COLUMN seq BIGINT NOT NULL DEFAULT 0 COMMENT '会话内单调序号' AFTER client_id;

-- 3. 幂等唯一索引：同一群同一 client_id 只允许一条
ALTER TABLE chat_message
    ADD UNIQUE KEY uk_chat_client (training_id, client_id);

-- 4. 按 seq 查询/排序索引
ALTER TABLE chat_message
    ADD KEY idx_chat_seq (training_id, seq);

-- 5. 历史消息回填：老数据没有 seq，用自增主键 message_id 兜底
UPDATE chat_message SET seq = message_id WHERE seq = 0;

-- 自检（只读）：
-- SELECT message_id, training_id, client_id, seq, sender_name, content
--   FROM chat_message ORDER BY training_id, seq LIMIT 20;
