package org.example.backend.search.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 全局检索专用的读库查询：只读，不改任何业务数据 */
@Repository
public class SearchIndexMapper {

    private final JdbcClient jdbc;

    public SearchIndexMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Map<String, Object>> training(Long trainingId) {
        return jdbc.sql("""
                SELECT training_id AS trainingId, training_name AS title, description,
                       teacher_id AS teacherId, status, scope_type AS scopeType,
                       scope_value AS scopeValue, start_time AS createTime
                FROM training WHERE training_id = :tid
                """).param("tid", trainingId).query().listOfRows()
                .stream().findFirst();
    }

    public List<Map<String, Object>> allTrainings() {
        return jdbc.sql("""
                SELECT training_id AS trainingId, training_name AS title, description,
                       teacher_id AS teacherId, status, scope_type AS scopeType,
                       scope_value AS scopeValue, start_time AS createTime
                FROM training
                """).query().listOfRows();
    }

    public Optional<Map<String, Object>> result(Long resultId) {
        return jdbc.sql("""
                SELECT r.result_id AS resultId, r.file_name AS title,
                       CONCAT_WS(' ', r.ai_comment, r.teacher_comment, t.training_name) AS content,
                       r.student_id AS ownerId, t.teacher_id AS teacherId, r.training_id AS trainingId,
                       r.submit_time AS createTime
                FROM train_result r
                INNER JOIN training t ON t.training_id = r.training_id
                WHERE r.result_id = :rid
                """).param("rid", resultId).query().listOfRows()
                .stream().findFirst();
    }

    public List<Map<String, Object>> allResults() {
        return jdbc.sql("""
                SELECT r.result_id AS resultId, r.file_name AS title,
                       CONCAT_WS(' ', r.ai_comment, r.teacher_comment, t.training_name) AS content,
                       r.student_id AS ownerId, t.teacher_id AS teacherId, r.training_id AS trainingId,
                       r.submit_time AS createTime
                FROM train_result r
                INNER JOIN training t ON t.training_id = r.training_id
                """).query().listOfRows();
    }

    public List<Map<String, Object>> allUsers() {
        return jdbc.sql("""
                SELECT u.user_id AS ownerId, u.username, u.real_name AS realName,
                       u.email, ro.role_name AS roleName
                FROM sys_user u
                LEFT JOIN sys_role ro ON ro.role_id = u.role_id
                WHERE u.deleted = 0
                """).query().listOfRows();
    }

    /** 学生所在班级的年级，用来判断 scope_type=2 的实训是否对他可见 */
    public Optional<String> studentGrade(Long userId) {
        return jdbc.sql("""
                SELECT c.grade
                FROM sys_user u
                INNER JOIN class c ON c.class_id = u.class_id
                WHERE u.user_id = :uid AND c.grade IS NOT NULL
                """).param("uid", userId).query(String.class).optional();
    }
}
