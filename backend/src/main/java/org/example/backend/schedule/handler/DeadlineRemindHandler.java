package org.example.backend.schedule.handler;

import org.example.backend.chat.service.ChatBroadcaster;
import org.example.backend.schedule.core.ScheduleContext;
import org.example.backend.schedule.core.TaskHandler;
import org.example.backend.schedule.mapper.ScheduleBizMapper;
import org.example.backend.schedule.service.NoticeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ② 截止前 2 小时群聊提醒。
 * 对截止时间落在未来 2 小时内、尚未提醒过的已发布实训：
 *   1. 往实训群发一条系统消息并 WebSocket 广播；
 *   2. 向范围内学生双写站内通知 + 预留邮件；
 *   3. 标记 remind_flag，防止重复提醒。
 */
@Component
public class DeadlineRemindHandler implements TaskHandler {

    private static final Logger log = LoggerFactory.getLogger(DeadlineRemindHandler.class);
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String SEQ_PREFIX = "chat:seq:";

    private final ScheduleBizMapper biz;
    private final NoticeService noticeService;
    private final ChatBroadcaster broadcaster;
    private final StringRedisTemplate redis;

    public DeadlineRemindHandler(ScheduleBizMapper biz,
                                 NoticeService noticeService,
                                 @Lazy ChatBroadcaster broadcaster,
                                 StringRedisTemplate redis) {
        this.biz = biz;
        this.noticeService = noticeService;
        this.broadcaster = broadcaster;
        this.redis = redis;
    }

    @Override
    public String code() {
        return "deadline_remind";
    }

    @Override
    public void execute(ScheduleContext ctx) {
        List<Map<String, Object>> candidates = biz.remindCandidates();
        int studentCount = 0;

        for (Map<String, Object> row : candidates) {
            Long trainingId = asLong(row.get("trainingId"));
            String trainingName = asString(row.get("trainingName"));
            LocalDateTime endTime = row.get("endTime") instanceof LocalDateTime ldt ? ldt : null;
            Integer scopeType = asInt(row.get("scopeType"));
            String scopeValue = asString(row.get("scopeValue"));
            String endText = endTime == null ? "-" : endTime.format(DATETIME);

            String content = "【截止提醒】实训《" + trainingName + "》将于 " + endText
                    + " 截止，请尚未提交成果的同学尽快提交。";

            // 1. 群系统消息落库并广播给在线成员（同样按群发 seq，保证顺序）
            Long seq = nextSeq(trainingId);
            Long messageId = biz.insertSystemMessage(trainingId, "系统通知", content, seq);
            broadcast(trainingId, messageId, seq, content);

            // 2. 范围内学生双写站内通知 + 邮件预留
            List<Map<String, Object>> students = biz.scopeStudents(scopeType, scopeValue);
            for (Map<String, Object> stu : students) {
                Long studentId = asLong(stu.get("userId"));
                String email = asString(stu.get("email"));
                noticeService.notify(studentId, "DEADLINE_REMIND", trainingId,
                        "实训截止提醒", content, email);
                studentCount++;
            }

            // 3. 标记已提醒
            biz.markRemind(trainingId);
        }

        ctx.addAffected(studentCount);
        ctx.setMessage("提醒 " + candidates.size() + " 个实训，通知 " + studentCount + " 名学生");
    }

    private void broadcast(Long trainingId, Long messageId, Long seq, String content) {
        if (broadcaster == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageId", messageId);
        payload.put("trainingId", trainingId);
        payload.put("senderId", 0L);
        payload.put("senderName", "系统通知");
        payload.put("clientId", null);
        payload.put("seq", seq);
        payload.put("content", content);
        payload.put("messageType", 2);
        payload.put("createTime", LocalDateTime.now().format(DATETIME));
        broadcaster.broadcast(trainingId, payload);
    }

    /** 同群 seq 严格递增；Redis 不可用时退化为时间戳兜底 */
    private Long nextSeq(Long trainingId) {
        try {
            Long seq = redis.opsForValue().increment(SEQ_PREFIX + trainingId);
            return seq == null ? 0L : seq;
        } catch (Exception e) {
            log.warn("[WS] 提醒消息 Redis 发号失败，trainingId={}", trainingId);
            return System.currentTimeMillis();
        }
    }

    private static Long asLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        try { return value == null ? null : Long.valueOf(String.valueOf(value)); }
        catch (NumberFormatException e) { return null; }
    }

    private static Integer asInt(Object value) {
        if (value instanceof Number n) return n.intValue();
        try { return value == null ? null : Integer.valueOf(String.valueOf(value)); }
        catch (NumberFormatException e) { return null; }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
