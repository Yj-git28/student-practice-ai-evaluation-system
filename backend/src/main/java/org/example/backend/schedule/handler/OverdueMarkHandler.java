package org.example.backend.schedule.handler;

import org.example.backend.schedule.core.ScheduleContext;
import org.example.backend.schedule.core.TaskHandler;
import org.example.backend.schedule.mapper.ScheduleBizMapper;
import org.example.backend.schedule.mapper.SubmitStatusMapper;
import org.example.backend.schedule.service.NoticeService;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ④ 超时未提交标记 + 通知。
 * 对已截止的已发布实训：
 *   1. 比对范围内学生与提交记录，未提交者在 train_submit_status 置为超时未提交；
 *   2. 首次提醒的学生双写站内通知 + 预留邮件，并标记 notify_flag；
 *   3. 给实训教师发一条未提交汇总通知（站内 + 邮件预留）。
 */
@Component
public class OverdueMarkHandler implements TaskHandler {

    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ScheduleBizMapper biz;
    private final SubmitStatusMapper submitStatusMapper;
    private final NoticeService noticeService;

    public OverdueMarkHandler(ScheduleBizMapper biz,
                              SubmitStatusMapper submitStatusMapper,
                              NoticeService noticeService) {
        this.biz = biz;
        this.submitStatusMapper = submitStatusMapper;
        this.noticeService = noticeService;
    }

    @Override
    public String code() {
        return "overdue_mark";
    }

    @Override
    public void execute(ScheduleContext ctx) {
        List<Map<String, Object>> trainings = biz.overdueTrainings();
        int marked = 0;
        int studentNotified = 0;

        for (Map<String, Object> training : trainings) {
            Long trainingId = asLong(training.get("trainingId"));
            String trainingName = asString(training.get("trainingName"));
            Long teacherId = asLong(training.get("teacherId"));
            Integer scopeType = asInt(training.get("scopeType"));
            String scopeValue = asString(training.get("scopeValue"));

            List<Map<String, Object>> students = biz.scopeStudents(scopeType, scopeValue);
            Set<Long> submitted = biz.submittedStudentIds(trainingId);

            // 已有状态记录的通知标记，避免重复提醒学生
            Map<Long, Integer> notifyFlagMap = new HashMap<>();
            for (Map<String, Object> row : submitStatusMapper.listByTraining(trainingId)) {
                notifyFlagMap.put(asLong(row.get("studentId")),
                        row.get("notifyFlag") instanceof Number n ? n.intValue() : 0);
            }

            List<String> unsubmitNames = new ArrayList<>();
            for (Map<String, Object> stu : students) {
                Long studentId = asLong(stu.get("userId"));
                String realName = asString(stu.get("realName"));
                String email = asString(stu.get("email"));
                if (submitted.contains(studentId)) {
                    continue;
                }

                // 标记超时未提交
                submitStatusMapper.upsert(trainingId, studentId, 2, null);
                marked++;
                unsubmitNames.add(realName == null ? String.valueOf(studentId) : realName);

                // 首次提醒的学生才发通知
                int notifiedFlag = notifyFlagMap.getOrDefault(studentId, 0);
                if (notifiedFlag == 0) {
                    String content = "【超时提醒】实训《" + trainingName + "》已于 "
                            + LocalDateTime.now().format(DATETIME) + " 截止，您尚未提交成果，请尽快联系教师说明情况。";
                    noticeService.notify(studentId, "OVERDUE_STUDENT", trainingId,
                            "实训超时未提交提醒", content, email);
                    submitStatusMapper.markNotify(trainingId, studentId);
                    studentNotified++;
                }
            }

            // 教师汇总通知（站内 + 邮件预留）
            if (teacherId != null && !unsubmitNames.isEmpty()) {
                String teacherEmail = biz.emailOf(teacherId).orElse(null);
                String names = String.join("、", unsubmitNames);
                if (names.length() > 500) {
                    names = names.substring(0, 500) + " 等";
                }
                String teacherContent = "【超时汇总】实训《" + trainingName + "》已截止，未提交学生 "
                        + unsubmitNames.size() + " 人：" + names;
                noticeService.notify(teacherId, "OVERDUE_TEACHER", trainingId,
                        "实训未提交情况汇总", teacherContent, teacherEmail);
            }
        }

        ctx.addAffected(marked);
        ctx.setMessage("标记超时未提交 " + marked + " 人，新通知 " + studentNotified + " 名学生");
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
