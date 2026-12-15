package org.example.backend.analytics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 数据大屏 / 实时推荐模块的建表器。
 *
 * 为什么要自动建表：这是新增模块，只在 main 分支，队友的库里没有这两张表。
 * 用 CREATE TABLE IF NOT EXISTS 保证幂等：启动多少次都只建一次，且不动任何已有表。
 * 建表失败只打日志不阻断启动——大屏挂了不能拖累登录、提交作业这些主流程。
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
            // 行为明细表：一条事件一行，只追加不更新
            jdbc.sql("""
                    CREATE TABLE IF NOT EXISTS screen_behavior_event (
                        event_id    BIGINT       NOT NULL AUTO_INCREMENT,
                        user_id     BIGINT       NULL,
                        role_code   VARCHAR(32)  NULL,
                        event_type  VARCHAR(32)  NOT NULL,
                        page        VARCHAR(128) NULL,
                        target_type VARCHAR(32)  NULL,
                        target_id   BIGINT       NULL,
                        keyword     VARCHAR(128) NULL,
                        duration_ms INT          NULL,
                        extra       VARCHAR(512) NULL,
                        client_id   VARCHAR(64)  NULL,
                        created_at  DATETIME(3)  NOT NULL,
                        PRIMARY KEY (event_id),
                        KEY idx_be_time (created_at),
                        KEY idx_be_user (user_id, created_at),
                        KEY idx_be_type (event_type, created_at)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """).update();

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

            log.info("[analytics] 行为采集表已就绪：screen_behavior_event / screen_feature_minute");
        } catch (Exception e) {
            log.warn("[analytics] 行为采集表初始化失败（不影响业务功能）：{}", e.getMessage());
        }
    }
}
