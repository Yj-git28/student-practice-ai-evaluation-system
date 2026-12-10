package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 定时任务配置表 sys_schedule_task */
@Repository
public class ScheduleTaskMapper {

    private final JdbcClient jdbc;

    public ScheduleTaskMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static final String BASE_SELECT = """
            SELECT task_id AS taskId, task_code AS taskCode, task_name AS taskName,
                   trigger_type AS triggerType, interval_minutes AS intervalMinutes,
                   cron_expr AS cronExpr, enabled, max_retry AS maxRetry,
                   last_run_at AS lastRunAt, next_run_at AS nextRunAt, remark,
                   create_time AS createTime, update_time AS updateTime
            FROM sys_schedule_task
            """;

    /** 后台列表：全部任务 */
    public List<Map<String, Object>> selectAll() {
        return jdbc.sql(BASE_SELECT + " ORDER BY task_id ASC")
                .query().listOfRows();
    }

    /** 到点且启用的任务：next_run_at 为空视为待首次执行 */
    public List<Map<String, Object>> listDue() {
        return jdbc.sql(BASE_SELECT + """
                WHERE enabled = 1 AND (next_run_at IS NULL OR next_run_at <= NOW())
                ORDER BY task_id ASC
                """)
                .query().listOfRows();
    }

    public Optional<Map<String, Object>> selectByCode(String code) {
        return jdbc.sql(BASE_SELECT + " WHERE task_code = :code")
                .param("code", code)
                .query().listOfRows().stream().findFirst();
    }

    /** 后台修改：触发方式、间隔、cron、开关、最大重试、备注 */
    public int updateConfig(String code, Integer triggerType, Integer intervalMinutes,
                            String cronExpr, Integer enabled, Integer maxRetry, String remark) {
        return jdbc.sql("""
                UPDATE sys_schedule_task
                SET trigger_type = :triggerType,
                    interval_minutes = :intervalMinutes,
                    cron_expr = NULLIF(:cronExpr, ''),
                    enabled = :enabled,
                    max_retry = :maxRetry,
                    remark = :remark
                WHERE task_code = :code
                """)
                .param("code", code)
                .param("triggerType", triggerType == null ? 1 : triggerType)
                .param("intervalMinutes", intervalMinutes == null ? 5 : intervalMinutes)
                .param("cronExpr", cronExpr)
                .param("enabled", enabled == null ? 1 : enabled)
                .param("maxRetry", maxRetry == null ? 3 : maxRetry)
                .param("remark", remark)
                .update();
    }

    /** 执行回写：上次执行时间与下次应执行时间 */
    public void updateRunState(String code, LocalDateTime lastRunAt, LocalDateTime nextRunAt) {
        jdbc.sql("""
                UPDATE sys_schedule_task
                SET last_run_at = :lastRunAt, next_run_at = :nextRunAt
                WHERE task_code = :code
                """)
                .param("code", code)
                .param("lastRunAt", lastRunAt)
                .param("nextRunAt", nextRunAt)
                .update();
    }
}
