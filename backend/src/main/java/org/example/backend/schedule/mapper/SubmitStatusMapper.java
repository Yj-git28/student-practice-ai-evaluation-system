package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 实训提交状态表 train_submit_status */
@Repository
public class SubmitStatusMapper {

    private final JdbcClient jdbc;

    public SubmitStatusMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 存在则更新状态，不存在则插入；submitTime 为空表示未提交 */
    public void upsert(Long trainingId, Long studentId, int status, LocalDateTime submitTime) {
        jdbc.sql("""
                INSERT INTO train_submit_status(training_id, student_id, submit_status, submit_time)
                VALUES (:tid, :sid, :status, :submitTime)
                ON DUPLICATE KEY UPDATE
                    submit_status = :status, submit_time = COALESCE(:submitTime, submit_time)
                """)
                .param("tid", trainingId)
                .param("sid", studentId)
                .param("status", status)
                .param("submitTime", submitTime)
                .update();
    }

    /** 某实训的提交状态记录 */
    public List<Map<String, Object>> listByTraining(Long trainingId) {
        return jdbc.sql("""
                SELECT student_id AS studentId, submit_status AS submitStatus,
                       submit_time AS submitTime, notify_flag AS notifyFlag
                FROM train_submit_status
                WHERE training_id = :tid
                """)
                .param("tid", trainingId)
                .query().listOfRows();
    }

    /** 标记超时提醒已发送 */
    public void markNotify(Long trainingId, Long studentId) {
        jdbc.sql("""
                UPDATE train_submit_status SET notify_flag = 1
                WHERE training_id = :tid AND student_id = :sid
                """)
                .param("tid", trainingId)
                .param("sid", studentId)
                .update();
    }
}
