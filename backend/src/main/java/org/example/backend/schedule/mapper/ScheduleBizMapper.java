package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 定时任务跨表业务查询：实训候选、范围学生、提交情况、每日统计口径 */
@Repository
public class ScheduleBizMapper {

    private final JdbcClient jdbc;

    public ScheduleBizMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 截止前 2 小时内、尚未提醒过的已发布实训 */
    public List<Map<String, Object>> remindCandidates() {
        return jdbc.sql("""
                SELECT t.training_id AS trainingId, t.training_name AS trainingName,
                       t.teacher_id AS teacherId, u.real_name AS teacherName,
                       t.end_time AS endTime, t.scope_type AS scopeType, t.scope_value AS scopeValue
                FROM training t
                LEFT JOIN sys_user u ON u.user_id = t.teacher_id
                WHERE t.status = 1 AND COALESCE(t.remind_flag, 0) = 0
                  AND t.end_time IS NOT NULL
                  AND t.end_time BETWEEN NOW() AND DATE_ADD(NOW(), INTERVAL 2 HOUR)
                ORDER BY t.end_time ASC
                """)
                .query().listOfRows();
    }

    /** 已截止、仍需检查超时未提交的已发布实训 */
    public List<Map<String, Object>> overdueTrainings() {
        return jdbc.sql("""
                SELECT t.training_id AS trainingId, t.training_name AS trainingName,
                       t.teacher_id AS teacherId, u.real_name AS teacherName,
                       t.end_time AS endTime, t.scope_type AS scopeType, t.scope_value AS scopeValue
                FROM training t
                LEFT JOIN sys_user u ON u.user_id = t.teacher_id
                WHERE t.status = 1 AND t.end_time IS NOT NULL AND t.end_time < NOW()
                ORDER BY t.training_id ASC
                """)
                .query().listOfRows();
    }

    /**
     * 实训范围内的在册学生。
     * scopeType=1 全员；scopeType=3 本人（无学生，返回空由调用方兜底）；
     * scopeType=2 按年级匹配 class.grade。
     */
    public List<Map<String, Object>> scopeStudents(Integer scopeType, String scopeValue) {
        int type = scopeType == null ? 1 : scopeType;
        return jdbc.sql("""
                SELECT u.user_id AS userId, u.real_name AS realName, u.email AS email
                FROM sys_user u
                JOIN sys_role r ON r.role_id = u.role_id
                WHERE r.role_code = 'STUDENT' AND u.status = 1 AND u.deleted = 0
                  AND (
                      :type = 1 OR :type = 3
                      OR (:type = 2 AND EXISTS (
                          SELECT 1 FROM class c WHERE c.class_id = u.class_id AND c.grade = :scopeValue
                      ))
                  )
                ORDER BY u.user_id ASC
                """)
                .param("type", type)
                .param("scopeValue", scopeValue)
                .query().listOfRows();
    }

    /** 某实训已提交成果的学生 ID 集合 */
    public Set<Long> submittedStudentIds(Long trainingId) {
        return jdbc.sql("""
                SELECT DISTINCT student_id FROM train_result WHERE training_id = :tid
                """)
                .param("tid", trainingId)
                .query(Long.class).list()
                .stream().collect(Collectors.toSet());
    }

    public Optional<String> emailOf(Long userId) {
        return jdbc.sql("SELECT email FROM sys_user WHERE user_id = :uid")
                .param("uid", userId)
                .query(String.class).optional();
    }

    /** 已发布实训数 */
    /** 已发布实训数 */
    public int countPublishedTrainings() {
        Integer c = jdbc.sql("SELECT COUNT(1) FROM training WHERE status = 1")
                .query(Integer.class).single();
        return c == null ? 0 : c;
    }

    /** 在册学生总数（演示口径的应提交基数） */
    public int countAllStudents() {
        Integer c = jdbc.sql("""
                SELECT COUNT(1) FROM sys_user u
                JOIN sys_role r ON r.role_id = u.role_id
                WHERE r.role_code = 'STUDENT' AND u.status = 1 AND u.deleted = 0
                """)
                .query(Integer.class).single();
        return c == null ? 0 : c;
    }

    /** 某日期有提交记录的去重学生数 */
    public int countSubmittedOn(LocalDate date) {
        Integer c = jdbc.sql("""
                SELECT COUNT(DISTINCT student_id) FROM train_result
                WHERE DATE(submit_time) = :date
                """)
                .param("date", date)
                .query(Integer.class).single();
        return c == null ? 0 : c;
    }

    /** 某日期提交成果的平均分：复核分优先，其次 AI 初评分；无数据返回空 */
    public Optional<Double> avgScoreOn(LocalDate date) {
        return jdbc.sql("""
                SELECT AVG(COALESCE(final_score, ai_score)) FROM train_result
                WHERE DATE(submit_time) = :date
                """)
                .param("date", date)
                .query(Double.class).optional();
    }

    /** 清理已过期或已使用的登录验证码，返回删除条数 */
    public int cleanExpiredCodes() {
        return jdbc.sql("""
                DELETE FROM sys_login_code
                WHERE expire_at < NOW() OR used = 1
                """)
                .update();
    }

    /** 标记实训截止前提醒已发送 */
    public void markRemind(Long trainingId) {
        jdbc.sql("""
                UPDATE training SET remind_flag = 1, remind_time = NOW()
                WHERE training_id = :tid
                """)
                .param("tid", trainingId)
                .update();
    }

    /** 写入一条系统群消息（message_type=2），返回消息主键；seq 由调用方按群发号 */
    public Long insertSystemMessage(Long trainingId, String senderName, String content, Long seq) {
        jdbc.sql("""
                INSERT INTO chat_message(training_id, sender_id, sender_name, client_id, seq, content, message_type)
                VALUES (:tid, 0, :sname, :cid, :seq, :content, 2)
                """)
                .param("tid", trainingId)
                .param("sname", senderName)
                .param("cid", null)
                .param("seq", seq)
                .param("content", content)
                .update();
        Long id = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        return id == null ? 0L : id;
    }
}
