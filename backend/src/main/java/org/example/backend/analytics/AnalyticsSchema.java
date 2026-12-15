package org.example.backend.analytics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 数据大屏 / 实时推荐模块所需的表结构。
 *
 * 行为事件表不再单独建：统一用队友的 sys_behavior_event（V14__behavior_event.sql），
 * 本类只保证它存在、并补上大屏要用的三个可空列（keyword / duration_ms / target_role）。
 * 全部幂等：老库上跑只加列，不会重建、不会动数据。
 * 失败只打日志不阻断启动——大屏挂了不能拖累登录、提交作业这些主流程。
 */
@Component
public class AnalyticsSchema implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsSchema.class);

    private final JdbcClient jdbc;

    public AnalyticsSchema(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            // 兜底建表：新库上直接可用；老库上 IF NOT EXISTS 什么都不做
            jdbc.sql("""
                    CREATE TABLE IF NOT EXISTS sys_behavior_event (
                        event_id        BIGINT       NOT NULL AUTO_INCREMENT,
                        user_id         BIGINT       NULL,
                        username        VARCHAR(64)  NULL,
                        real_name       VARCHAR(64)  NULL,
                        role_code       VARCHAR(32)  NULL,
                        class_id        BIGINT       NULL,
                        event_type      VARCHAR(32)  NOT NULL,
                        event_name      VARCHAR(64)  NOT NULL,
                        target_id       VARCHAR(64)  NULL,
                        target_type     VARCHAR(32)  NULL,
                        page_path       VARCHAR(255) NULL,
                        referrer_path   VARCHAR(255) NULL,
                        request_url     VARCHAR(255) NULL,
                        request_method  VARCHAR(10)  NULL,
                        response_status INT          NULL,
                        cost_ms         BIGINT       NULL,
                        success         TINYINT      NULL,
                        event_payload   TEXT         NULL,
                        client_ip       VARCHAR(64)  NULL,
                        user_agent      VARCHAR(512) NULL,
                        event_time      DATETIME     NOT NULL,
                        create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (event_id),
                        KEY idx_user_time (user_id, event_time),
                        KEY idx_event_time (event_type, event_time)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """).update();

            // 大屏需要的三个列：热词、停留时长、目标角色
            addColumnIfMissing("keyword", "ALTER TABLE sys_behavior_event ADD COLUMN keyword VARCHAR(64) NULL COMMENT '搜索关键词/大屏热词' AFTER target_type");
            addColumnIfMissing("duration_ms", "ALTER TABLE sys_behavior_event ADD COLUMN duration_ms INT NULL COMMENT '页面停留时长(毫秒)' AFTER keyword");
            addColumnIfMissing("target_role", "ALTER TABLE sys_behavior_event ADD COLUMN target_role VARCHAR(32) NULL COMMENT '事件发生时的角色快照' AFTER duration_ms");

            // 每分钟特征快照：由定时任务把 Redis 实时特征落库，供大屏趋势与事后分析
            jdbc.sql("""
                    CREATE TABLE IF NOT EXISTS screen_feature_minute (
                        bucket     DATETIME     NOT NULL,
                        metric     VARCHAR(32)  NOT NULL,
                        val        DECIMAL(12,2) NOT NULL DEFAULT 0,
                        updated_at DATETIME     NOT NULL,
                        PRIMARY KEY (bucket, metric)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """).update();

            log.info("[analytics] 行为事件表已就绪：sys_behavior_event（含 keyword/duration_ms/target_role）/ screen_feature_minute");
        } catch (Exception e) {
            log.warn("[analytics] 行为采集表初始化失败（不影响业务功能）：{}", e.getMessage());
        }
    }

    /** 加列前先查 information_schema，避免每次启动都刷 "Duplicate column" 报错 */
    private void addColumnIfMissing(String column, String ddl) {
        try {
            Long n = jdbc.sql("""
                    SELECT COUNT(1) FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_behavior_event'
                      AND COLUMN_NAME = :col
                    """).param("col", column).query(Long.class).single();
            if (n != null && n > 0) return;
            jdbc.sql(ddl).update();
            log.info("[analytics] sys_behavior_event 已补列：{}", column);
        } catch (Exception e) {
            log.warn("[analytics] 补列 {} 失败（不影响已有功能）：{}", column, e.getMessage());
        }
    }
}
