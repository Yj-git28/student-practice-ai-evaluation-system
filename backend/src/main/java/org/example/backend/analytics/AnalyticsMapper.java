package org.example.backend.analytics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 数据大屏模块的所有 SQL。
 *
 * 统一约定：
 *   teacherId 非空 = 只看这个教师名下的实训（教师视角）
 *   studentId 非空 = 只看这个学生自己的成果（学生视角）
 *   两个都空       = 全量（管理员视角）
 * 这样一套 SQL 能服务三种角色，不用写三份。
 */
@Repository
public class AnalyticsMapper {

    private final JdbcClient jdbc;

    public AnalyticsMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /* ==================== 写入 ==================== */

    public void insertEvent(Long userId, String roleCode, BehaviorEventDTO e, String clientId, Timestamp at) {
        jdbc.sql("""
                INSERT INTO sys_behavior_event(user_id, role_code, event_type, event_name, page_path,
                                           target_type, target_id, keyword, duration_ms, target_role,
                                           event_payload, event_time)
                VALUES (:userId, :roleCode, :eventType, :eventName, :page,
                        :targetType, :targetId, :keyword, :durationMs, :roleCode,
                        :extra, :eventTime)
                """)
                .param("userId", userId)
                .param("roleCode", roleCode)
                .param("eventType", upper(e.eventType(), 32))
                .param("eventName", truncate(e.eventType(), 64))
                .param("page", truncate(e.page(), 255))
                .param("targetType", truncate(e.targetType(), 32))
                .param("targetId", e.targetId() == null ? null : String.valueOf(e.targetId()))
                .param("keyword", truncate(e.keyword(), 64))
                .param("durationMs", e.durationMs())
                .param("extra", truncate(e.extra(), 512))
                .param("eventTime", at)
                .update();
    }

    /**
     * 批量写入：一条 SQL 插多行。
     * 为什么必须批量：共享库是跨机器的，单条 INSERT 一次往返 300ms 左右，
     * 20 条埋点逐条写要 6 秒，前端 keepalive 早就断了；拼成一条只要一次往返。
     *
     * 落的是队友那张 sys_behavior_event（团队统一的行为事件表），不再单独建表：
     *   event_type 统一大写枚举（PAGE_VIEW/SEARCH/SUBMIT/...），和他的统计口径一致；
     *   event_name 保留我们的小写事件名，便于按业务名筛；
     *   keyword / duration_ms / target_role 是本次为他这张表新增的三个可空列。
     *
     * rows 里每个元素按列顺序排：userId, roleCode, eventType, page, targetType,
     * targetId, keyword, durationMs, extra, clientId, createdAt
     */
    public int insertEvents(List<Object[]> rows) {
        if (rows == null || rows.isEmpty()) return 0;
        StringBuilder sb = new StringBuilder("""
                INSERT INTO sys_behavior_event(user_id, role_code, event_type, event_name, page_path,
                                               target_type, target_id, keyword, duration_ms, target_role,
                                               event_payload, event_time)
                VALUES """);
        List<Object> params = new ArrayList<>(rows.size() * 12);
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("(?,?,?,?,?,?,?,?,?,?,?,?)");
        }
        for (Object[] r : rows) {
            params.add(r[0]);                                   // user_id
            params.add(r[1]);                                   // role_code
            params.add(upper((String) r[2], 32));                // event_type（大写枚举）
            params.add(truncate((String) r[2], 64));             // event_name（小写业务名）
            params.add(r[3]);                                   // page_path
            params.add(r[4]);                                   // target_type
            params.add(r[5] == null ? null : String.valueOf(r[5])); // target_id（目标表是 varchar）
            params.add(r[6]);                                   // keyword
            params.add(r[7]);                                   // duration_ms
            params.add(r[1]);                                   // target_role
            params.add(r[8]);                                   // event_payload（放 extra）
            params.add(r[10]);                                  // event_time
        }
        return jdbc.sql(sb.toString()).params(params.toArray()).update();
    }

    /** 每分钟特征落库，主键冲突就覆盖 */
    public void upsertMinuteFeature(Timestamp bucket, String metric, double val) {
        jdbc.sql("""
                INSERT INTO screen_feature_minute(bucket, metric, val, updated_at)
                VALUES (:bucket, :metric, :val, NOW())
                ON DUPLICATE KEY UPDATE val = :val, updated_at = NOW()
                """)
                .param("bucket", bucket)
                .param("metric", metric)
                .param("val", val)
                .update();
    }

    /* ==================== 指标 ==================== */

    public long countSubmitToday(Long teacherId, Long studentId) {
        StringBuilder sql = new StringBuilder("""
                SELECT COUNT(1) FROM train_result r
                """);
        if (teacherId != null) sql.append(" JOIN training t ON t.training_id = r.training_id");
        sql.append(" WHERE r.submit_time >= CURDATE()");
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        if (studentId != null) sql.append(" AND r.student_id = :studentId");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        if (studentId != null) spec = spec.param("studentId", studentId);
        Long n = spec.query(Long.class).single();
        return n == null ? 0 : n;
    }

    public long countPendingReview(Long teacherId) {
        StringBuilder sql = new StringBuilder("""
                SELECT COUNT(1) FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                WHERE r.final_score IS NULL AND r.ai_score IS NOT NULL
                """);
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        Long n = spec.query(Long.class).single();
        return n == null ? 0 : n;
    }

    public Double avgScore(Long teacherId, Long studentId) {
        StringBuilder sql = new StringBuilder("""
                SELECT AVG(COALESCE(r.final_score, r.ai_score)) FROM train_result r
                """);
        if (teacherId != null) sql.append(" JOIN training t ON t.training_id = r.training_id");
        sql.append(" WHERE COALESCE(r.final_score, r.ai_score) IS NOT NULL");
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        if (studentId != null) sql.append(" AND r.student_id = :studentId");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        if (studentId != null) spec = spec.param("studentId", studentId);
        return spec.query(Double.class).optional().orElse(null);
    }

    /** 近 N 分钟每分钟提交数；返回 [minute, cnt] */
    public List<Map<String, Object>> submitTrend(int minutes, Long teacherId, Long studentId) {
        StringBuilder sql = new StringBuilder("""
                SELECT DATE_FORMAT(r.submit_time, '%H:%i') AS minute, COUNT(1) AS cnt
                FROM train_result r
                """);
        if (teacherId != null) sql.append(" JOIN training t ON t.training_id = r.training_id");
        sql.append(" WHERE r.submit_time >= DATE_SUB(NOW(), INTERVAL :minutes MINUTE)");
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        if (studentId != null) sql.append(" AND r.student_id = :studentId");
        sql.append(" GROUP BY minute ORDER BY minute");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("minutes", minutes);
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        if (studentId != null) spec = spec.param("studentId", studentId);
        return spec.query().listOfRows();
    }

    /** 近 N 分钟每分钟活跃人数（按 PAGE_VIEW 去重 userId） */
    public List<Map<String, Object>> activeTrend(int minutes) {
        return jdbc.sql("""
                SELECT DATE_FORMAT(event_time, '%H:%i') AS minute, COUNT(DISTINCT user_id) AS cnt
                FROM sys_behavior_event
                WHERE event_time >= DATE_SUB(NOW(), INTERVAL :minutes MINUTE)
                  AND event_type = 'PAGE_VIEW' AND user_id IS NOT NULL
                GROUP BY minute ORDER BY minute
                """)
                .param("minutes", minutes)
                .query().listOfRows();
    }

    /** 分数分布：五个区间，一次查询出全部 */
    public Map<String, Object> scoreBuckets(Long teacherId, Long studentId) {
        StringBuilder sql = new StringBuilder("""
                SELECT
                  SUM(CASE WHEN s < 60  THEN 1 ELSE 0 END) AS b0,
                  SUM(CASE WHEN s >= 60 AND s < 70 THEN 1 ELSE 0 END) AS b1,
                  SUM(CASE WHEN s >= 70 AND s < 80 THEN 1 ELSE 0 END) AS b2,
                  SUM(CASE WHEN s >= 80 AND s < 90 THEN 1 ELSE 0 END) AS b3,
                  SUM(CASE WHEN s >= 90 THEN 1 ELSE 0 END) AS b4
                FROM (
                  SELECT COALESCE(r.final_score, r.ai_score) AS s
                  FROM train_result r
                """);
        if (teacherId != null) sql.append(" JOIN training t ON t.training_id = r.training_id");
        sql.append(" WHERE COALESCE(r.final_score, r.ai_score) IS NOT NULL");
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        if (studentId != null) sql.append(" AND r.student_id = :studentId");
        sql.append(") x");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        if (studentId != null) spec = spec.param("studentId", studentId);
        List<Map<String, Object>> rows = spec.query().listOfRows();
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    /* ==================== 排行榜 ==================== */

    public List<Map<String, Object>> topStudents(Long teacherId, int limit) {
        return jdbc.sql("""
                SELECT u.real_name AS name, ROUND(AVG(COALESCE(r.final_score, r.ai_score)), 1) AS value
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                JOIN sys_user u ON u.user_id = r.student_id
                WHERE t.teacher_id = :teacherId AND COALESCE(r.final_score, r.ai_score) IS NOT NULL
                GROUP BY r.student_id, u.real_name
                ORDER BY value DESC LIMIT :limit
                """)
                .param("teacherId", teacherId).param("limit", limit)
                .query().listOfRows();
    }

    public List<Map<String, Object>> classRanking(int limit) {
        return jdbc.sql("""
                SELECT c.class_name AS name, ROUND(AVG(COALESCE(r.final_score, r.ai_score)), 1) AS value
                FROM train_result r
                JOIN sys_user u ON u.user_id = r.student_id
                JOIN class c ON c.class_id = u.class_id
                WHERE COALESCE(r.final_score, r.ai_score) IS NOT NULL
                GROUP BY c.class_id, c.class_name
                ORDER BY value DESC LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    public List<Map<String, Object>> recentScores(Long studentId, int limit) {
        return jdbc.sql("""
                SELECT t.training_name AS name, COALESCE(r.final_score, r.ai_score) AS value
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                WHERE r.student_id = :studentId AND COALESCE(r.final_score, r.ai_score) IS NOT NULL
                ORDER BY r.submit_time DESC LIMIT :limit
                """)
                .param("studentId", studentId).param("limit", limit)
                .query().listOfRows();
    }

    /* ==================== 推荐来源 ==================== */

    public List<Map<String, Object>> pendingReviewList(Long teacherId, int limit) {
        return jdbc.sql("""
                SELECT r.result_id AS id, r.file_name AS title, u.real_name AS studentName,
                       t.training_name AS trainingName, r.submit_time AS submitTime,
                       r.ai_score AS aiScore
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                JOIN sys_user u ON u.user_id = r.student_id
                WHERE t.teacher_id = :teacherId AND r.final_score IS NULL AND r.ai_score IS NOT NULL
                ORDER BY r.submit_time ASC LIMIT :limit
                """)
                .param("teacherId", teacherId).param("limit", limit)
                .query().listOfRows();
    }

    public List<Map<String, Object>> lowScoreStudents(Long teacherId, int limit) {
        return jdbc.sql("""
                SELECT u.real_name AS name, ROUND(AVG(COALESCE(r.final_score, r.ai_score)), 1) AS avgScore,
                       COUNT(1) AS total
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                JOIN sys_user u ON u.user_id = r.student_id
                WHERE t.teacher_id = :teacherId AND COALESCE(r.final_score, r.ai_score) IS NOT NULL
                GROUP BY r.student_id, u.real_name
                HAVING avgScore < 60
                ORDER BY avgScore ASC LIMIT :limit
                """)
                .param("teacherId", teacherId).param("limit", limit)
                .query().listOfRows();
    }

    public List<Map<String, Object>> teacherUpcoming(Long teacherId, int limit) {
        return jdbc.sql("""
                SELECT training_id AS id, training_name AS title, end_time AS endTime,
                       (SELECT COUNT(1) FROM train_result r WHERE r.training_id = t.training_id) AS submitted
                FROM training t
                WHERE t.teacher_id = :teacherId AND t.status = 1 AND t.end_time > NOW()
                ORDER BY t.end_time ASC LIMIT :limit
                """)
                .param("teacherId", teacherId).param("limit", limit)
                .query().listOfRows();
    }

    /** 学生没交的、已发布且可见的实训，按截止时间升序 */
    public List<Map<String, Object>> studentUndone(Long studentId, String grade, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.training_id AS id, t.training_name AS title, t.end_time AS endTime,
                       TIMESTAMPDIFF(HOUR, NOW(), t.end_time) AS hoursLeft
                FROM training t
                LEFT JOIN train_result r ON r.training_id = t.training_id AND r.student_id = :studentId
                WHERE t.status = 1 AND r.result_id IS NULL
                """);
        if (grade != null && !grade.isBlank()) {
            sql.append(" AND (t.scope_type = 1 OR t.scope_type = 3 OR (t.scope_type = 2 AND t.scope_value = :grade))");
        }
        sql.append(" ORDER BY t.end_time ASC LIMIT :limit");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString())
                .param("studentId", studentId).param("limit", limit);
        if (grade != null && !grade.isBlank()) spec = spec.param("grade", grade);
        return spec.query().listOfRows();
    }

    public List<Map<String, Object>> studentWeakTrainings(Long studentId, int limit) {
        return jdbc.sql("""
                SELECT t.training_id AS id, t.training_name AS title,
                       COALESCE(r.final_score, r.ai_score) AS score
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                WHERE r.student_id = :studentId
                  AND COALESCE(r.final_score, r.ai_score) < 60
                ORDER BY r.submit_time DESC LIMIT :limit
                """)
                .param("studentId", studentId).param("limit", limit)
                .query().listOfRows();
    }

    public List<Map<String, Object>> adminBacklog(int limit) {
        return jdbc.sql("""
                SELECT u.real_name AS name, COUNT(1) AS cnt
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                JOIN sys_user u ON u.user_id = t.teacher_id
                WHERE r.final_score IS NULL AND r.ai_score IS NOT NULL
                GROUP BY t.teacher_id, u.real_name
                ORDER BY cnt DESC LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    public List<Map<String, Object>> adminActiveClasses(int limit) {
        return jdbc.sql("""
                SELECT c.class_name AS name, COUNT(1) AS cnt
                FROM train_result r
                JOIN sys_user u ON u.user_id = r.student_id
                JOIN class c ON c.class_id = u.class_id
                WHERE r.submit_time >= DATE_SUB(NOW(), INTERVAL 7 DAY)
                GROUP BY c.class_id, c.class_name
                ORDER BY cnt DESC LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    public long countUsers(String roleCode) {
        Long n = jdbc.sql("""
                SELECT COUNT(1) FROM sys_user u
                JOIN sys_role r ON r.role_id = u.role_id
                WHERE u.deleted = 0 AND r.role_code = :roleCode
                """)
                .param("roleCode", roleCode).query(Long.class).single();
        return n == null ? 0 : n;
    }

    public long countTrainings(Long teacherId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(1) FROM training t WHERE 1 = 1");
        if (teacherId != null) sql.append(" AND t.teacher_id = :teacherId");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        if (teacherId != null) spec = spec.param("teacherId", teacherId);
        Long n = spec.query(Long.class).single();
        return n == null ? 0 : n;
    }

    public long countStudentResults(Long studentId) {
        Long n = jdbc.sql("SELECT COUNT(1) FROM train_result WHERE student_id = :studentId")
                .param("studentId", studentId).query(Long.class).single();
        return n == null ? 0 : n;
    }

    public String trainingName(Long trainingId) {
        return jdbc.sql("SELECT training_name FROM training WHERE training_id = :tid")
                .param("tid", trainingId).query(String.class).optional().orElse(null);
    }

    /** 学生所在班级的年级，用于判断 scope_type=2 的实训是否可见 */
    public String gradeOf(Long classId) {
        if (classId == null) return null;
        return jdbc.sql("SELECT grade FROM class WHERE class_id = :cid")
                .param("cid", classId).query(String.class).optional().orElse(null);
    }

    public List<Map<String, Object>> sampleUsers(int limit) {
        return jdbc.sql("""
                SELECT u.user_id AS userId, r.role_code AS roleCode
                FROM sys_user u JOIN sys_role r ON r.role_id = u.role_id
                WHERE u.deleted = 0 AND u.status = 1
                ORDER BY RAND() LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    public List<Map<String, Object>> countsByType(int hours) {
        return jdbc.sql("""
                SELECT LOWER(event_type) AS type, COUNT(1) AS cnt
                FROM sys_behavior_event
                WHERE event_time >= DATE_SUB(NOW(), INTERVAL :hours HOUR)
                GROUP BY event_type ORDER BY cnt DESC
                """)
                .param("hours", hours).query().listOfRows();
    }

    public List<Map<String, Object>> sampleTrainings(int limit) {
        return jdbc.sql("""
                SELECT training_id AS id, training_name AS name FROM training
                WHERE status = 1 ORDER BY RAND() LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    public List<Map<String, Object>> hotTrainingsFromDb(int limit) {
        return jdbc.sql("""
                SELECT t.training_name AS name, COUNT(1) AS value
                FROM train_result r
                JOIN training t ON t.training_id = r.training_id
                WHERE r.submit_time >= DATE_SUB(NOW(), INTERVAL 30 MINUTE)
                GROUP BY t.training_id, t.training_name
                ORDER BY value DESC LIMIT :limit
                """)
                .param("limit", limit).query().listOfRows();
    }

    /**
     * 管理员大屏切「教师视角」时要落到一个真实教师上，否则 teacher_id = 管理员自己，
     * 所有指标全是 0，演示看起来像坏了。这里取名下已发布实训最多的教师。
     */
    public Long pickTeacherId() {
        return jdbc.sql("""
                SELECT teacher_id FROM training
                WHERE teacher_id IS NOT NULL AND status = 1
                GROUP BY teacher_id
                ORDER BY COUNT(1) DESC, MAX(training_id) DESC
                LIMIT 1
                """).query(Long.class).optional().orElse(null);
    }

    /** 管理员切「学生视角」时挑一个真实有成果的学生 */
    public Long pickStudentId() {
        return jdbc.sql("""
                SELECT student_id FROM train_result
                GROUP BY student_id
                ORDER BY COUNT(1) DESC, MAX(result_id) DESC
                LIMIT 1
                """).query(Long.class).optional().orElse(null);
    }

    public Long classIdOf(Long userId) {
        if (userId == null) return null;
        return jdbc.sql("SELECT class_id FROM sys_user WHERE user_id = :id")
                .param("id", userId).query(Long.class).optional().orElse(null);
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String upper(String s, int max) {
        if (s == null) return null;
        String v = s.toUpperCase(java.util.Locale.ROOT);
        return v.length() <= max ? v : v.substring(0, max);
    }
}
