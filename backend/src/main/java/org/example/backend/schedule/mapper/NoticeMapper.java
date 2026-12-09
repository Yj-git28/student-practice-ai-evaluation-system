package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** 站内通知表 sys_notice */
@Repository
public class NoticeMapper {

    private final JdbcClient jdbc;

    public NoticeMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 写入一条站内通知，返回通知主键 */
    public Long insert(Long targetUserId, String noticeType, Long trainingId,
                       String title, String content) {
        jdbc.sql("""
                INSERT INTO sys_notice(target_user_id, notice_type, training_id, title, content)
                VALUES (:uid, :type, :tid, :title, :content)
                """)
                .param("uid", targetUserId)
                .param("type", noticeType)
                .param("tid", trainingId)
                .param("title", title)
                .param("content", content)
                .update();
        Long id = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        return id == null ? 0L : id;
    }

    /** 某用户的通知列表（未读优先，时间倒序） */
    public List<Map<String, Object>> listByUser(Long userId) {
        return jdbc.sql("""
                SELECT notice_id AS noticeId, notice_type AS noticeType, training_id AS trainingId,
                       title, content, read_flag AS readFlag, create_time AS createTime
                FROM sys_notice
                WHERE target_user_id = :uid
                ORDER BY read_flag ASC, notice_id DESC
                """)
                .param("uid", userId)
                .query().listOfRows();
    }

    public int unreadCount(Long userId) {
        Integer c = jdbc.sql("""
                SELECT COUNT(1) FROM sys_notice
                WHERE target_user_id = :uid AND read_flag = 0
                """)
                .param("uid", userId)
                .query(Integer.class).single();
        return c == null ? 0 : c;
    }

    /** 标记已读：只能操作本人通知 */
    public int markRead(Long noticeId, Long userId) {
        return jdbc.sql("""
                UPDATE sys_notice SET read_flag = 1
                WHERE notice_id = :id AND target_user_id = :uid
                """)
                .param("id", noticeId)
                .param("uid", userId)
                .update();
    }
}
