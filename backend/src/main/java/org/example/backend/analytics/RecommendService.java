package org.example.backend.analytics;

import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 实时推荐。
 *
 * 这里没有用机器学习模型，用的是"可解释的规则打分"——每条推荐都带一句人能看懂的理由。
 * 分数 0~1，越大越靠前；同一角色下按分数倒序，取前 8 条。
 *
 * 三条规则来源：
 *   教师：待批改（最紧急）> 低分学生 > 即将截止
 *   学生：未提交且快截止 > 低分需复盘 > 热门实训
 *   管理员：批改积压 > 活跃班级 > 热门实训
 *
 * 为什么不用模型：课设数据量只有几十上百条，训练不出有意义的模型；
 * 规则打分可解释、可调参，答辩时能说清"为什么推荐这条"。
 */
@Service
public class RecommendService {

    private final AnalyticsMapper mapper;

    public RecommendService(AnalyticsMapper mapper) {
        this.mapper = mapper;
    }

    public List<Map<String, Object>> forTeacher(Long teacherId) {
        List<Map<String, Object>> out = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        // 同一学生反复提交同一份文件时只推荐一次，避免大屏上出现三条一模一样的“待复核”
        Set<String> seenPending = new HashSet<>();
        int pendingAdded = 0;
        for (Map<String, Object> row : mapper.pendingReviewList(teacherId, 12)) {
            String key = str(row.get("studentName")) + "|" + str(row.get("title"));
            if (seenPending.contains(key) || pendingAdded >= 3) continue;
            seenPending.add(key);
            pendingAdded++;
            Long hours = hoursBetween(row.get("submitTime"), now);
            double score = Math.min(0.99, 0.88 + Math.min(hours, 72) / 720.0);
            out.add(item(
                    "待复核：" + str(row.get("studentName")) + "《" + str(row.get("title")) + "》",
                    "AI 初评 " + fmt(row.get("aiScore")) + " 分，已等待 " + hours + " 小时",
                    score, "待批改", "result", row.get("id")));
        }

        for (Map<String, Object> row : mapper.lowScoreStudents(teacherId, 2)) {
            out.add(item(
                    str(row.get("name")) + " 连续低分",
                    row.get("total") + " 次提交平均 " + fmt(row.get("avgScore")) + " 分，建议重点关注",
                    0.78, "需关注", "student", null));
        }

        for (Map<String, Object> row : mapper.teacherUpcoming(teacherId, 2)) {
            Long hours = hoursBetween(row.get("endTime"), now);
            if (hours <= 0) continue;
            out.add(item(
                    "即将截止：《" + str(row.get("title")) + "》",
                    "还剩 " + hours + " 小时，已提交 " + row.get("submitted") + " 份",
                    hours <= 24 ? 0.92 : 0.70, "截止提醒", "training", row.get("id")));
        }

        return sortAndCap(out);
    }

    public List<Map<String, Object>> forStudent(Long studentId, String grade, List<Map<String, Object>> hotTrainings) {
        List<Map<String, Object>> out = new ArrayList<>();

        for (Map<String, Object> row : mapper.studentUndone(studentId, grade, 3)) {
            Object hl = row.get("hoursLeft");
            long hours = hl == null ? 0 : Long.parseLong(String.valueOf(hl));
            double score = hours <= 0 ? 0.60 : hours <= 24 ? 0.96 : hours <= 72 ? 0.86 : 0.72;
            out.add(item(
                    "待完成：《" + str(row.get("title")) + "》",
                    hours <= 0 ? "已截止，尽快补交" : "还剩 " + hours + " 小时截止，你还没提交",
                    score, "待提交", "training", row.get("id")));
        }

        for (Map<String, Object> row : mapper.studentWeakTrainings(studentId, 2)) {
            out.add(item(
                    "建议复盘：《" + str(row.get("title")) + "》",
                    "本次得分 " + fmt(row.get("score")) + "，低于及格线",
                    0.74, "需复盘", "training", row.get("id")));
        }

        int i = 0;
        for (Map<String, Object> hot : hotTrainings) {
            if (i++ >= 2) break;
            out.add(item(
                    "热门：《" + str(hot.get("name")) + "》",
                    "近 30 分钟 " + hot.get("value") + " 次浏览/提交，同学都在看",
                    0.55, "热门", "training", hot.get("id")));
        }

        return sortAndCap(out);
    }

    public List<Map<String, Object>> forAdmin(List<Map<String, Object>> hotTrainings) {
        List<Map<String, Object>> out = new ArrayList<>();

        for (Map<String, Object> row : mapper.adminBacklog(2)) {
            out.add(item(
                    str(row.get("name")) + " 批改积压",
                    "有 " + row.get("cnt") + " 份 AI 初评等待复核",
                    0.90, "积压", "user", null));
        }

        for (Map<String, Object> row : mapper.adminActiveClasses(2)) {
            out.add(item(
                    str(row.get("name")) + " 提交最活跃",
                    "近 7 天提交 " + row.get("cnt") + " 份",
                    0.80, "活跃班级", "class", null));
        }

        int i = 0;
        for (Map<String, Object> hot : hotTrainings) {
            if (i++ >= 2) break;
            out.add(item(
                    "热门实训：《" + str(hot.get("name")) + "》",
                    "近 30 分钟 " + hot.get("value") + " 次浏览/提交",
                    0.62, "热门", "training", hot.get("id")));
        }

        return sortAndCap(out);
    }

    private List<Map<String, Object>> sortAndCap(List<Map<String, Object>> list) {
        list.sort(Comparator.comparingDouble(
                (Map<String, Object> m) -> ((Number) m.get("score")).doubleValue()).reversed());
        return list.size() <= 8 ? list : new ArrayList<>(list.subList(0, 8));
    }

    private Map<String, Object> item(String title, String reason, double score,
                                     String tag, String targetType, Object targetId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("reason", reason);
        m.put("score", Math.round(score * 100) / 100.0);
        m.put("tag", tag);
        m.put("targetType", targetType);
        m.put("targetId", targetId);
        return m;
    }

    private static long hoursBetween(Object time, LocalDateTime now) {
        if (time == null) return 0;
        try {
            LocalDateTime t = time instanceof Timestamp ts ? ts.toLocalDateTime()
                    : LocalDateTime.parse(String.valueOf(time).replace(' ', 'T'));
            long h = Duration.between(t, now).toHours();
            return Math.max(0, h);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String fmt(Object v) {
        if (v == null) return "-";
        if (v instanceof Number n) return String.valueOf(Math.round(n.doubleValue() * 10) / 10.0);
        return String.valueOf(v);
    }
}
