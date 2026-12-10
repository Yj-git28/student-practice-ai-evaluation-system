-- ============================================================
-- V14 Flink 实时统计结果表
-- 适用库：training_eval（MySQL 8）
-- 说明：可重复执行（幂等）。Flink 作业按“实训 × 窗口”聚合后 upsert 本表。
-- 字段口径与 flink-job 的 TrainingStat 一一对应。
-- ============================================================

CREATE TABLE IF NOT EXISTS training_stat (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    training_id   BIGINT       NOT NULL COMMENT '实训ID',
    window_start  BIGINT       NOT NULL COMMENT '窗口开始时间，epoch 毫秒',
    window_end    BIGINT       NOT NULL COMMENT '窗口结束时间，epoch 毫秒',
    submit_count  INT          NOT NULL DEFAULT 0 COMMENT '窗口内提交数',
    avg_score     DECIMAL(5,1) NOT NULL DEFAULT 0 COMMENT '窗口内平均分',
    good_count    INT          NOT NULL DEFAULT 0 COMMENT '优（>=85）人数',
    pass_count    INT          NOT NULL DEFAULT 0 COMMENT '及格（60-84）人数',
    fail_count    INT          NOT NULL DEFAULT 0 COMMENT '不及格（<60）人数',
    updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_training_window (training_id, window_start)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'Flink 实时统计结果表';
