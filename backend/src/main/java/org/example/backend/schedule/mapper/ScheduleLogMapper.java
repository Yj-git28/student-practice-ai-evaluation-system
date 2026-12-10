package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** 定时任务执行日志表 sys_schedule_log */
@Repository
public class ScheduleLogMapper {

    private final JdbcClient jdbc;

    public ScheduleLogMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 写入一条 RUNNING 日志，返回日志主键 */
    public Long insertRunning(String taskCode, String instanceIp) {
        jdbc.sql("""
                INSERT INTO sys_schedule_log(task_code, instance_ip, status, retry_count)
                VALUES (:code, :ip, 'RUNNING', 0)
                """)
                .param("code", taskCode)
                .param("ip", instanceIp)
                .update();
        Long id = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        return id == null ? 0L : id;
    }

    /** 结束回写：状态、重试次数、影响条数、摘要/报错 */
    public void finish(Long logId, String status, int retryCount, int affectedCount, String message) {
        String safeMsg = message == null ? null : (message.length() > 1000 ? message.substring(0, 1000) : message);
        jdbc.sql("""
                UPDATE sys_schedule_log
                SET end_time = NOW(), status = :status, retry_count = :retry,
                    affected_count = :affected, message = :msg
                WHERE log_id = :id
                """)
                .param("id", logId)
                .param("status", status)
                .param("retry", retryCount)
                .param("affected", affectedCount)
                .param("msg", safeMsg)
                .update();
    }

    /** 最近执行日志（后台日志页），可按任务编码过滤 */
    public List<Map<String, Object>> listRecent(String taskCode, int limit) {
        int size = Math.min(Math.max(limit, 1), 500);
        StringBuilder sql = new StringBuilder("""
                SELECT log_id AS logId, task_code AS taskCode, instance_ip AS instanceIp,
                       start_time AS startTime, end_time AS endTime, status,
                       retry_count AS retryCount, affected_count AS affectedCount, message
                FROM sys_schedule_log
                WHERE 1 = 1
                """);
        if (taskCode != null && !taskCode.isBlank()) {
            sql.append(" AND task_code = :code");
        }
        sql.append(" ORDER BY log_id DESC LIMIT :limit");
        var spec = jdbc.sql(sql.toString()).param("limit", size);
        if (taskCode != null && !taskCode.isBlank()) {
            spec = spec.param("code", taskCode);
        }
        return spec.query().listOfRows();
    }

    /**
     * 上一次失败的重试次数：取最新一条非成功日志的 retry_count；
     * 没有失败记录或最新一条已成功，返回 0。
     */
    public int lastRetryCount(String taskCode) {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT status, retry_count AS retryCount
                FROM sys_schedule_log
                WHERE task_code = :code
                ORDER BY log_id DESC LIMIT 1
                """)
                .param("code", taskCode)
                .query().listOfRows();
        if (rows.isEmpty()) {
            return 0;
        }
        Map<String, Object> row = rows.get(0);
        String status = row.get("status") == null ? "" : String.valueOf(row.get("status"));
        if ("SUCCESS".equals(status)) {
            return 0;
        }
        Object retry = row.get("retryCount");
        return retry instanceof Number n ? n.intValue() : 0;
    }
}
