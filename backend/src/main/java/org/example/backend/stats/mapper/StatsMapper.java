package org.example.backend.stats.mapper;

import org.example.backend.stats.dto.BehaviorEventDTO;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Repository
public class StatsMapper {

    private final JdbcClient jdbc;

    public StatsMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 今日全量页面访问去重人数 */
    public int countTodayVisitors() {
        Integer count = jdbc.sql("""
                SELECT COUNT(DISTINCT user_id)
                FROM sys_behavior_event
                WHERE event_type = 'PAGE_VIEW'
                  AND DATE(event_time) = CURDATE()
                  AND user_id IS NOT NULL
                """).query(Integer.class).single();
        return count == null ? 0 : count;
    }

    /**
     * 教师范围内今日访问人数。
     * 口径：访问行为关联到该教师实训下的学生；若行为表尚未落数据，结果会为 0。
     */
    public int countTodayVisitorsByTeacher(Long teacherId) {
        Integer count = jdbc.sql("""
                SELECT COUNT(DISTINCT e.user_id)
                FROM sys_behavior_event e
                INNER JOIN train_result r ON r.student_id = e.user_id
                INNER JOIN training t ON t.training_id = r.training_id
                WHERE e.event_type = 'PAGE_VIEW'
                  AND DATE(e.event_time) = CURDATE()
                  AND e.user_id IS NOT NULL
                  AND t.teacher_id = :teacherId
                """)
                .param("teacherId", teacherId)
                .query(Integer.class)
                .single();
        return count == null ? 0 : count;
    }

    /** 今日全量成果提交次数 */
    public int countTodaySubmits() {
        Integer count = jdbc.sql("""
                SELECT COUNT(1)
                FROM train_result
                WHERE DATE(submit_time) = CURDATE()
                """).query(Integer.class).single();
        return count == null ? 0 : count;
    }

    /** 教师本人发布实训下的今日提交次数 */
    public int countTodaySubmitsByTeacher(Long teacherId) {
        Integer count = jdbc.sql("""
                SELECT COUNT(1)
                FROM train_result r
                INNER JOIN training t ON t.training_id = r.training_id
                WHERE t.teacher_id = :teacherId
                  AND DATE(r.submit_time) = CURDATE()
                """)
                .param("teacherId", teacherId)
                .query(Integer.class)
                .single();
        return count == null ? 0 : count;
    }

    /** 教师：每个学生提交次数 */
    public List<Map<String, Object>> listStudentSubmitsByTeacher(Long teacherId) {
        return jdbc.sql("""
                SELECT r.student_id AS studentId,
                       u.username AS username,
                       u.real_name AS realName,
                       c.class_name AS className,
                       COUNT(1) AS submitCount,
                       MAX(r.submit_time) AS lastSubmitTime
                FROM train_result r
                INNER JOIN training t ON t.training_id = r.training_id
                LEFT JOIN sys_user u ON u.user_id = r.student_id
                LEFT JOIN class c ON c.class_id = u.class_id
                WHERE t.teacher_id = :teacherId
                GROUP BY r.student_id, u.username, u.real_name, c.class_name
                ORDER BY submitCount DESC, lastSubmitTime DESC
                """)
                .param("teacherId", teacherId)
                .query()
                .listOfRows();
    }

    /** 管理员：全量学生提交次数 */
    public List<Map<String, Object>> listAllStudentSubmits() {
        return jdbc.sql("""
                SELECT r.student_id AS studentId,
                       u.username AS username,
                       u.real_name AS realName,
                       c.class_name AS className,
                       COUNT(1) AS submitCount,
                       MAX(r.submit_time) AS lastSubmitTime
                FROM train_result r
                LEFT JOIN sys_user u ON u.user_id = r.student_id
                LEFT JOIN class c ON c.class_id = u.class_id
                GROUP BY r.student_id, u.username, u.real_name, c.class_name
                ORDER BY submitCount DESC, lastSubmitTime DESC
                """)
                .query()
                .listOfRows();
    }

    /** 今日失败接口数量 */
    public int countTodayFailedApis() {
        Integer count = jdbc.sql("""
                SELECT COUNT(1)
                FROM sys_behavior_event
                WHERE event_type = 'API'
                  AND success = 0
                  AND DATE(event_time) = CURDATE()
                """).query(Integer.class).single();
        return count == null ? 0 : count;
    }

    /** 今日失败接口按接口聚合明细 */
    public List<Map<String, Object>> listTodayFailedApis() {
        return jdbc.sql("""
                SELECT request_url AS apiUrl,
                       request_method AS method,
                       COUNT(1) AS failCount,
                       MAX(response_status) AS sampleStatus,
                       MAX(event_time) AS lastFailTime
                FROM sys_behavior_event
                WHERE event_type = 'API'
                  AND success = 0
                  AND DATE(event_time) = CURDATE()
                GROUP BY request_url, request_method
                ORDER BY failCount DESC, lastFailTime DESC
                """)
                .query()
                .listOfRows();
    }

    /** 批量写入前端上报事件；用户身份由服务层补充。 */
    public void insertEvent(Long userId, String username, String realName, String roleCode, Long classId,
                            String clientIp, String userAgent, BehaviorEventDTO event) {
        LocalDateTime eventTime = event.getEventTime() == null ? LocalDateTime.now() : event.getEventTime();
        jdbc.sql("""
                INSERT INTO sys_behavior_event(
                    user_id, username, real_name, role_code, class_id,
                    event_type, event_name, target_id, target_type,
                    page_path, referrer_path, request_url, request_method,
                    response_status, cost_ms, success, event_payload,
                    client_ip, user_agent, event_time
                ) VALUES (
                    :userId, :username, :realName, :roleCode, :classId,
                    :eventType, :eventName, :targetId, :targetType,
                    :pagePath, :referrerPath, :requestUrl, :requestMethod,
                    :responseStatus, :costMs, :success, :payload,
                    :clientIp, :userAgent, :eventTime
                )
                """)
                .param("userId", userId)
                .param("username", trim(username, 64))
                .param("realName", trim(realName, 64))
                .param("roleCode", trim(roleCode, 32))
                .param("classId", classId)
                .param("eventType", trim(event.getEventType(), 32))
                .param("eventName", trim(event.getEventName(), 64))
                .param("targetId", trim(event.getTargetId(), 64))
                .param("targetType", trim(event.getTargetType(), 32))
                .param("pagePath", trim(event.getPagePath(), 255))
                .param("referrerPath", trim(event.getReferrerPath(), 255))
                .param("requestUrl", trim(event.getRequestUrl(), 255))
                .param("requestMethod", trim(event.getRequestMethod(), 10))
                .param("responseStatus", event.getResponseStatus())
                .param("costMs", event.getCostMs())
                .param("success", event.getSuccess() == null ? null : (event.getSuccess() ? 1 : 0))
                .param("payload", trim(event.getPayload(), 2000))
                .param("clientIp", trim(clientIp, 64))
                .param("userAgent", trim(userAgent, 512))
                .param("eventTime", eventTime)
                .update();
    }

    private String trim(String value, int maxLength) {
        if (value == null) return null;
        String text = value.trim();
        if (text.isEmpty()) return null;
        return text.length() > maxLength ? text.substring(0, maxLength) : text;
    }
}
