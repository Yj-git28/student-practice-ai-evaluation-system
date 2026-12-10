-- ============================================================
-- V14 定时任务调度 + 站内通知（双写：站内信 + 邮件预留）
-- 适用库：training_eval（MySQL 8）
-- 说明：幂等可重复执行。
--   1. 任务配置表 sys_schedule_task（周期/开关后台可改）
--   2. 任务执行日志表 sys_schedule_log（成功/失败/重试/影响条数）
--   3. 提交状态表 train_submit_status（超时未提交标记落点）
--   4. 每日统计表 stat_daily（前一天实训数/提交率/平均分/未提交人数）
--   5. 站内通知表 sys_notice（学生/教师接收提醒）
--   6. training 补截止提醒标记列
--   7. 四个定时任务默认配置种子 + 后台菜单/按钮权限
-- ============================================================

-- ---------- 1. 任务配置表 ----------
CREATE TABLE IF NOT EXISTS sys_schedule_task (
    task_id          BIGINT(20)   NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_code        VARCHAR(64)  NOT NULL COMMENT '任务编码（唯一，对应处理器 code）',
    task_name        VARCHAR(128) NOT NULL COMMENT '任务名称',
    trigger_type     TINYINT(4)   NOT NULL DEFAULT 1 COMMENT '触发方式：1=固定间隔 2=cron（预留）',
    interval_minutes INT          NOT NULL DEFAULT 5 COMMENT '间隔分钟数（trigger_type=1）',
    cron_expr        VARCHAR(64)  NULL COMMENT 'cron 表达式（trigger_type=2 预留）',
    enabled          TINYINT(4)   NOT NULL DEFAULT 1 COMMENT '开关：1 启用 0 停用',
    max_retry        INT          NOT NULL DEFAULT 3 COMMENT '最大重试次数',
    last_run_at      DATETIME     NULL COMMENT '上次执行时间',
    next_run_at      DATETIME     NULL COMMENT '下次应执行时间',
    remark           VARCHAR(255) NULL COMMENT '备注',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (task_id),
    UNIQUE KEY uk_task_code (task_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务配置（后台可改周期/开关）';

-- ---------- 2. 任务执行日志表 ----------
CREATE TABLE IF NOT EXISTS sys_schedule_log (
    log_id         BIGINT(20)   NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_code      VARCHAR(64)  NOT NULL COMMENT '任务编码',
    instance_ip    VARCHAR(64)  NULL COMMENT '执行实例 IP（多实例排查用）',
    start_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开始时间',
    end_time       DATETIME     NULL COMMENT '结束时间',
    status         VARCHAR(16)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCESS/FAIL/DEAD',
    retry_count    INT          NOT NULL DEFAULT 0 COMMENT '当前第几次重试',
    affected_count INT          NOT NULL DEFAULT 0 COMMENT '影响条数',
    message        VARCHAR(1000) NULL COMMENT '结果摘要或报错信息',
    PRIMARY KEY (log_id),
    KEY idx_log_code (task_code, start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务执行日志';

-- ---------- 3. 提交状态表（train_result 只存已提交成果，未提交在此标记） ----------
CREATE TABLE IF NOT EXISTS train_submit_status (
    status_id     BIGINT(20)  NOT NULL AUTO_INCREMENT COMMENT '主键',
    training_id   BIGINT(20)  NOT NULL COMMENT '实训ID',
    student_id    BIGINT(20)  NOT NULL COMMENT '学生ID',
    submit_status TINYINT(4)  NOT NULL DEFAULT 0 COMMENT '0 未提交 1 已提交 2 超时未提交',
    submit_time   DATETIME    NULL COMMENT '提交时间（已提交回填）',
    notify_flag   TINYINT(4)  NOT NULL DEFAULT 0 COMMENT '超时提醒是否已发：1 已发 0 未发',
    create_time   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (status_id),
    UNIQUE KEY uk_ts (training_id, student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='实训提交状态（含超时未提交标记）';

-- ---------- 4. 每日统计表 ----------
CREATE TABLE IF NOT EXISTS stat_daily (
    stat_id        BIGINT(20)    NOT NULL AUTO_INCREMENT COMMENT '主键',
    stat_date      DATE          NOT NULL COMMENT '统计日期（前一天）',
    training_count INT           NOT NULL DEFAULT 0 COMMENT '实训数',
    submit_count   INT           NOT NULL DEFAULT 0 COMMENT '已提交人数（去重）',
    unsubmit_count INT           NOT NULL DEFAULT 0 COMMENT '未提交人数',
    submit_rate    DECIMAL(5,2)  NOT NULL DEFAULT 0.00 COMMENT '提交率（%）',
    avg_score      DECIMAL(5,2)  NULL COMMENT '平均分（复核分优先，其次 AI 初评分）',
    create_time    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (stat_id),
    UNIQUE KEY uk_stat_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='每日实训数据统计';

-- ---------- 5. 站内通知表 ----------
CREATE TABLE IF NOT EXISTS sys_notice (
    notice_id      BIGINT(20)   NOT NULL AUTO_INCREMENT COMMENT '主键',
    target_user_id BIGINT(20)   NOT NULL COMMENT '接收人ID，关联 sys_user.user_id',
    notice_type    VARCHAR(32)  NOT NULL COMMENT 'DEADLINE_REMIND/OVERDUE_STUDENT/OVERDUE_TEACHER',
    training_id    BIGINT(20)   NULL COMMENT '关联实训ID',
    title          VARCHAR(128) NOT NULL COMMENT '通知标题',
    content        VARCHAR(1000) NOT NULL COMMENT '通知内容',
    read_flag      TINYINT(4)   NOT NULL DEFAULT 0 COMMENT '0 未读 1 已读',
    create_time    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (notice_id),
    KEY idx_notice_user (target_user_id, read_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内通知（与邮件双写）';

-- ---------- 6. training 补截止提醒标记列（不存在才加） ----------
DROP PROCEDURE IF EXISTS v14_ensure_training_cols;
DELIMITER //
CREATE PROCEDURE v14_ensure_training_cols()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'training' AND COLUMN_NAME = 'remind_flag'
    ) THEN
        ALTER TABLE training ADD COLUMN remind_flag TINYINT(4) NOT NULL DEFAULT 0
            COMMENT '截止前提醒是否已发：1 已发 0 未发';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'training' AND COLUMN_NAME = 'remind_time'
    ) THEN
        ALTER TABLE training ADD COLUMN remind_time DATETIME NULL COMMENT '截止前提醒发送时间';
    END IF;
END //
DELIMITER ;
CALL v14_ensure_training_cols();
DROP PROCEDURE IF EXISTS v14_ensure_training_cols;

-- ---------- 7. 四个定时任务默认配置（INSERT IGNORE 幂等） ----------
INSERT IGNORE INTO sys_schedule_task
    (task_code, task_name, trigger_type, interval_minutes, cron_expr, enabled, max_retry, remark)
VALUES
    ('clean_code',       '清理过期验证码',     1, 5,    NULL, 1, 3, '清理已过期/已使用的登录验证码'),
    ('deadline_remind',  '截止前2小时群聊提醒', 1, 5,    NULL, 1, 3, '实训截止前 2 小时向群内与学生推送提醒'),
    ('daily_stats',     '每日数据统计',       1, 1440, NULL, 1, 3, '统计前一天实训数/提交率/平均分/未提交人数'),
    ('overdue_mark',    '超时未提交标记通知',   1, 5,    NULL, 1, 3, '截止后标记未提交学生并通知学生与教师');

-- ---------- 8. 后台菜单与按钮权限 ----------

-- 定时任务管理菜单（仅管理员）
INSERT IGNORE INTO sys_permission(parent_id, perm_name, perm_type, perm_code, perm_path, icon, sort)
VALUES (0, '定时任务', 1, 'schedule:list', '/system/schedule', 'Timer', 9);

-- 定时任务编辑按钮（父菜单 schedule:list）
INSERT IGNORE INTO sys_permission(parent_id, perm_name, perm_type, perm_code, perm_path, icon, sort)
SELECT p.permission_id, '修改任务配置', 2, 'schedule:edit', NULL, NULL, 1
FROM sys_permission p WHERE p.perm_code = 'schedule:list';

-- 消息通知菜单（教师 / 学生 / 管理员均可进入）
INSERT IGNORE INTO sys_permission(parent_id, perm_name, perm_type, perm_code, perm_path, icon, sort)
VALUES (0, '消息通知', 1, 'notice:list', '/notice', 'Bell', 10);

-- 授权：定时任务菜单与按钮 → 管理员
INSERT IGNORE INTO sys_role_permission(role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.role_code = 'ADMIN'
  AND p.perm_code IN ('schedule:list', 'schedule:edit');

-- 授权：消息通知菜单 → 教师 / 学生 / 管理员
INSERT IGNORE INTO sys_role_permission(role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM sys_role r CROSS JOIN sys_permission p
WHERE p.perm_code = 'notice:list'
  AND r.role_code IN ('TEACHER', 'STUDENT', 'ADMIN');

-- ============================================================
-- 自检（只读）：
-- SELECT task_code, task_name, interval_minutes, enabled, max_retry FROM sys_schedule_task;
-- SELECT perm_code, perm_name, perm_type, perm_path FROM sys_permission
--   WHERE perm_code IN ('schedule:list','schedule:edit','notice:list');
-- ============================================================
