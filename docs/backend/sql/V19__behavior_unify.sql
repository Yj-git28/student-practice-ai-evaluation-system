-- ============================================================
-- V19 行为采集统一到 sys_behavior_event
-- 适用库：training_eval（MySQL 8 / MariaDB 10.5+）
-- 幂等：可重复执行。
--
-- 背景：V14__behavior_event.sql 已经建了团队唯一的行为事件表 sys_behavior_event，
--       大屏模块最初另建了 screen_behavior_event，导致同一动作记两遍、报表分散。
--       本脚本把大屏需要的三个字段补到团队表上，不再维护第二张表。
--
-- 改动点：
--   1. sys_behavior_event 增补三列（都可空，老代码 INSERT 不受影响）：
--        keyword      搜索关键词（大屏热词榜）
--        duration_ms  页面停留时长，毫秒（大屏趋势/停留分析）
--        target_role  事件发生时的角色快照
--   2. 历史数据迁移（可选，见文件末尾）：把 screen_behavior_event 的老明细搬进来，
--      事件类型大写对齐（page_view -> PAGE_VIEW），extra 落到 event_payload。
-- ============================================================

DROP PROCEDURE IF EXISTS behavior_v19_ensure;
DELIMITER //
CREATE PROCEDURE behavior_v19_ensure()
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.TABLES
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_behavior_event') THEN

        IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_behavior_event'
                         AND COLUMN_NAME = 'keyword') THEN
            ALTER TABLE sys_behavior_event
                ADD COLUMN keyword VARCHAR(64) NULL COMMENT '搜索关键词/大屏热词' AFTER target_type;
        END IF;

        IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_behavior_event'
                         AND COLUMN_NAME = 'duration_ms') THEN
            ALTER TABLE sys_behavior_event
                ADD COLUMN duration_ms INT NULL COMMENT '页面停留时长(毫秒)' AFTER keyword;
        END IF;

        IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_behavior_event'
                         AND COLUMN_NAME = 'target_role') THEN
            ALTER TABLE sys_behavior_event
                ADD COLUMN target_role VARCHAR(32) NULL COMMENT '事件发生时的角色快照' AFTER duration_ms;
        END IF;

    END IF;
END //
DELIMITER ;

CALL behavior_v19_ensure();
DROP PROCEDURE behavior_v19_ensure;

-- ------------------------------------------------------------
-- 历史数据迁移（只跑一次；已迁移过的库再跑会因主键自增而重复，需自己判断）
-- 表 screen_behavior_event 保留只读，确认不再需要后可以 DROP。
-- ------------------------------------------------------------
-- INSERT INTO sys_behavior_event
--     (user_id, role_code, event_type, event_name, page_path, target_type, target_id,
--      keyword, duration_ms, target_role, event_payload, event_time)
-- SELECT user_id, role_code, UPPER(event_type), event_type, page, target_type,
--        CAST(target_id AS CHAR), keyword, duration_ms, role_code, extra, created_at
-- FROM screen_behavior_event
-- WHERE created_at >= DATE_SUB(NOW(), INTERVAL 30 DAY);
