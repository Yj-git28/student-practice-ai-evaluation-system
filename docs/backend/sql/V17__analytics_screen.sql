-- ============================================================
-- V17 数据大屏 + 实时推荐（行为采集与实时特征）
-- 适用库：training_eval（MySQL 8 / MariaDB 10.5+）
-- 说明：可重复执行。
--
-- ⚠ 已被 V19__behavior_unify.sql 取代（行为明细表统一到团队表 sys_behavior_event）：
--   本文件里的 1) screen_behavior_event 是早期版本的独立表，仅用于兼容"已经执行过本脚本的库"，
--   新库不必再执行这一段；大屏现在读写的是 sys_behavior_event（V14 建表 + V19 补三列）。
--   2) screen_feature_minute 仍然有效，是实时特征的每分钟快照，继续保留。
--
-- 注意：后端启动时 AnalyticsSchema 也会自动建表/补列，
--       所以「不手动执行」也能跑起来；本文件的作用是给运维/队友在 Navicat 里
--       提前建表、或审核表结构（老师要看设计时直接打开这个文件）。
-- ============================================================

-- ---------- 1) 行为明细表：一条事件一行，只追加不更新 ----------
CREATE TABLE IF NOT EXISTS screen_behavior_event (
    event_id    BIGINT       NOT NULL AUTO_INCREMENT COMMENT '事件主键',
    user_id     BIGINT       NULL     COMMENT '触发用户，未登录为空',
    role_code   VARCHAR(32)  NULL     COMMENT '触发时角色快照：ADMIN/TEACHER/STUDENT',
    event_type  VARCHAR(32)  NOT NULL COMMENT 'page_view/view_training/submit/review/search/click/page_stay/screen_view',
    page        VARCHAR(128) NULL     COMMENT '路由路径，如 /layout/task-list',
    target_type VARCHAR(32)  NULL     COMMENT '目标类型：training/result/keyword',
    target_id   BIGINT       NULL     COMMENT '目标主键，配合 target_type 使用',
    keyword     VARCHAR(128) NULL     COMMENT '搜索关键词（event_type=search 时）',
    duration_ms INT          NULL     COMMENT '停留时长（page_stay 时）',
    extra       VARCHAR(512) NULL     COMMENT '附加信息，如 result:123 / score:88 / demo',
    client_id   VARCHAR(64)  NULL     COMMENT '浏览器实例标识，用于区分多标签页',
    created_at  DATETIME(3)  NOT NULL COMMENT '事件发生时间（毫秒精度，禁止未来时间）',
    PRIMARY KEY (event_id),
    KEY idx_be_time (created_at),
    KEY idx_be_user (user_id, created_at),
    KEY idx_be_type (event_type, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '用户行为明细（数据大屏埋点）';

-- ---------- 2) 每分钟特征快照：实时指标落库，供事后回看 ----------
CREATE TABLE IF NOT EXISTS screen_feature_minute (
    bucket     DATETIME      NOT NULL COMMENT '分钟桶（秒与毫秒截断为 0）',
    metric     VARCHAR(32)   NOT NULL COMMENT '指标名：online/events/submit/search',
    val        DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '该分钟的指标值',
    updated_at DATETIME      NOT NULL COMMENT '最后一次写入时间',
    PRIMARY KEY (bucket, metric)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '大屏实时特征的分钟快照';

-- ---------- 执行后自检（只读） ----------
-- SHOW TABLES LIKE 'screen_behavior_event';
-- SHOW TABLES LIKE 'screen_feature_minute';
-- DESC screen_behavior_event;

-- ---------- 演示造数（可选，让大屏立刻有曲线） ----------
-- 方式 A（推荐）：登录管理员账号，点大屏上的「造演示数据」按钮，调接口
--   POST /api/screen/seed?count=200
-- 方式 B：命令行
--   curl -X POST "http://localhost:8080/api/screen/seed?count=200" -H "Authorization: Bearer <管理员token>"
-- 说明：seed 只在 screen_behavior_event 里写 extra='demo' 的假行为（铺在最近 30 分钟），
--       不碰 train_result / training / sys_user 任何真实业务表。
