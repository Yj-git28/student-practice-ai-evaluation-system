package org.example.backend.analytics;

import org.example.backend.security.LoginUser;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 大屏数据装配：把「MySQL 历史数据 + Redis 实时特征 + 推荐规则」拼成一份快照。
 *
 * 为什么要拼成"一份快照"而不是前端调 N 个接口：
 *   大屏每 5 秒刷新一次，如果前端同时打 6 个接口，
 *   既容易让几次请求的数据版本不一致（图上今天的数、卡片昨天的数），
 *   也会给后端造成不必要的压力。一次拿全，前端整体替换，数字永远自洽。
 *
 * 3 秒缓存：多个大屏同时打开（投屏 + 笔记本）时，5 秒一轮的推送只算一次。
 */
@Service
public class ScreenService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long CACHE_MS = 3000;
    private static final int TREND_MINUTES = 30;

    private final AnalyticsMapper mapper;
    private final RealtimeFeatureService realtime;
    private final RecommendService recommend;

    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public ScreenService(AnalyticsMapper mapper, RealtimeFeatureService realtime, RecommendService recommend) {
        this.mapper = mapper;
        this.realtime = realtime;
        this.recommend = recommend;
    }

    /**
     * @param requestedRole 只有管理员可以切换视角（teacher/student/admin），其他人强制本人角色
     */
    public Map<String, Object> overview(LoginUser user, String requestedRole) {
        String role = resolveRole(user, requestedRole);
        String cacheKey = role + ":" + user.getUserId();
        CacheEntry hit = cache.get(cacheKey);
        long now = System.currentTimeMillis();
        if (hit != null && now - hit.at < CACHE_MS) {
            return hit.data;
        }
        Map<String, Object> data = build(user, role);
        cache.put(cacheKey, new CacheEntry(now, data));
        if (cache.size() > 64) {
            cache.entrySet().removeIf(e -> now - e.getValue().at > CACHE_MS * 3);
        }
        return data;
    }

    private String resolveRole(LoginUser user, String requestedRole) {
        String own = user.getRoleCode() == null ? "" : user.getRoleCode().toUpperCase();
        if ("ADMIN".equals(own) && requestedRole != null && !requestedRole.isBlank()) {
            String r = requestedRole.toUpperCase();
            if (List.of("ADMIN", "TEACHER", "STUDENT").contains(r)) return r;
        }
        if (List.of("ADMIN", "TEACHER", "STUDENT").contains(own)) return own;
        return "STUDENT";
    }

    private Map<String, Object> build(LoginUser user, String role) {
        String own = user.getRoleCode() == null ? "" : user.getRoleCode().toUpperCase();
        Long teacherId = null;
        Long studentId = null;
        String grade = null;
        String demoNote = null;

        if ("TEACHER".equals(role)) {
            if ("TEACHER".equals(own)) {
                teacherId = user.getUserId();
            } else {
                // 管理员切教师视角：落到一个真实教师，否则全 0 看不出效果
                teacherId = mapper.pickTeacherId();
                demoNote = "示例";
            }
        } else if ("STUDENT".equals(role)) {
            if ("STUDENT".equals(own)) {
                studentId = user.getUserId();
                grade = mapper.gradeOf(user.getClassId());
            } else {
                studentId = mapper.pickStudentId();
                grade = mapper.gradeOf(mapper.classIdOf(studentId));
                demoNote = "示例";
            }
        }

        Map<String, Object> features = realtime.features();
        List<Map<String, Object>> hotTrainings = (List<Map<String, Object>>) features.get("hotTrainings");
        // 推荐里也要用到实训名，所以先统一补好标题，别让推荐只拿到 id
        List<Map<String, Object>> hotEnriched = enrichHot(hotTrainings);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", role);
        out.put("viewerRole", user.getRoleCode());
        out.put("roleName", roleName(role));
        out.put("scopeLabel", scopeLabel(role, teacherId, studentId, demoNote));
        out.put("serverTime", LocalDateTime.now().format(DATETIME_FMT));
        out.put("generatedAt", System.currentTimeMillis());
        out.put("kpi", kpi(role, teacherId, studentId, features));
        out.put("trend", trend(teacherId, studentId));
        out.put("scoreBuckets", buckets(teacherId, studentId));
        out.put("hotTrainings", hotEnriched);
        out.put("hotKeywords", features.get("hotKeywords"));
        out.put("ranking", ranking(role, teacherId, studentId));
        out.put("recommend", recommendations(role, teacherId, studentId, grade, hotEnriched));
        out.put("alerts", alerts(teacherId, studentId, features));
        return out;
    }

    private Map<String, Object> kpi(String role, Long teacherId, Long studentId, Map<String, Object> features) {
        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("online", features.get("online"));
        kpi.put("eventsPerMin", features.get("eventsPerMin"));
        kpi.put("todaySubmit", mapper.countSubmitToday(teacherId, studentId));
        Double avg = mapper.avgScore(teacherId, studentId);
        kpi.put("avgScore", avg == null ? null : Math.round(avg * 10) / 10.0);

        if ("TEACHER".equals(role)) {
            kpi.put("pendingReview", mapper.countPendingReview(teacherId));
            kpi.put("myTrainings", mapper.countTrainings(teacherId));
        } else if ("STUDENT".equals(role)) {
            kpi.put("myResults", mapper.countStudentResults(studentId));
            kpi.put("submitPerMin", features.get("submitPerMin"));
        } else {
            kpi.put("pendingReview", mapper.countPendingReview(null));
            kpi.put("totalUsers", mapper.countUsers("STUDENT"));
            kpi.put("totalTrainings", mapper.countTrainings(null));
        }
        return kpi;
    }

    /** 30 分钟趋势：每分钟一个点，缺的分钟补 0，避免折线断开 */
    private Map<String, Object> trend(Long teacherId, Long studentId) {
        List<String> labels = new ArrayList<>();
        LocalTime start = LocalTime.now().minusMinutes(TREND_MINUTES - 1L).withSecond(0).withNano(0);
        for (int i = 0; i < TREND_MINUTES; i++) {
            labels.add(start.plusMinutes(i).format(TIME_FMT));
        }

        Map<String, Long> submitMap = toMap(mapper.submitTrend(TREND_MINUTES, teacherId, studentId));
        Map<String, Long> activeMap = toMap(mapper.activeTrend(TREND_MINUTES));

        List<Long> submit = new ArrayList<>();
        List<Long> active = new ArrayList<>();
        for (String label : labels) {
            submit.add(submitMap.getOrDefault(label, 0L));
            active.add(activeMap.getOrDefault(label, 0L));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("labels", labels);
        out.put("submit", submit);
        out.put("active", active);
        return out;
    }

    private Map<String, Long> toMap(List<Map<String, Object>> rows) {
        Map<String, Long> m = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object k = row.get("minute");
            Object v = row.get("cnt");
            if (k == null || v == null) continue;
            m.put(String.valueOf(k), toLong(v));
        }
        return m;
    }

    /** JDBC 返回的 SUM/COUNT 可能是 BigDecimal / Long / Integer，统一按 long 处理，避免 "3.0" 解析炸掉 */
    private static long toLong(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private Map<String, Object> buckets(Long teacherId, Long studentId) {
        Map<String, Object> row = mapper.scoreBuckets(teacherId, studentId);
        List<Long> values = new ArrayList<>();
        for (String key : List.of("b0", "b1", "b2", "b3", "b4")) {
            values.add(toLong(row.get(key)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("labels", List.of("不及格", "60-69", "70-79", "80-89", "90+"));
        out.put("values", values);
        return out;
    }

    /** Redis 里只有实训 id，这里补上标题；Redis 没数据时退回数据库统计（近 30 分钟提交数） */
    private List<Map<String, Object>> enrichHot(List<Map<String, Object>> hot) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (hot != null && !hot.isEmpty()) {
            for (Map<String, Object> item : hot) {
                Object id = item.get("id");
                String name = id == null ? null : mapper.trainingName(Long.valueOf(String.valueOf(id)));
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", id);
                m.put("name", name == null ? ("实训 #" + id) : name);
                m.put("value", item.get("value"));
                out.add(m);
            }
            return out;
        }
        for (Map<String, Object> row : mapper.hotTrainingsFromDb(5)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", null);
            m.put("name", row.get("name"));
            m.put("value", row.get("value"));
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> ranking(String role, Long teacherId, Long studentId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if ("TEACHER".equals(role)) {
            out.put("title", "学生平均分 TOP5");
            out.put("unit", "分");
            out.put("items", mapper.topStudents(teacherId, 5));
        } else if ("STUDENT".equals(role)) {
            out.put("title", "我最近 5 次成绩");
            out.put("unit", "分");
            out.put("items", mapper.recentScores(studentId, 5));
        } else {
            out.put("title", "班级平均分 TOP5");
            out.put("unit", "分");
            out.put("items", mapper.classRanking(5));
        }
        return out;
    }

    private List<Map<String, Object>> recommendations(String role, Long teacherId, Long studentId,
                                                      String grade, List<Map<String, Object>> hotTrainings) {
        if ("TEACHER".equals(role)) return recommend.forTeacher(teacherId);
        if ("STUDENT".equals(role)) return recommend.forStudent(studentId, grade, hotTrainings);
        return recommend.forAdmin(hotTrainings);
    }

    private List<String> alerts(Long teacherId, Long studentId, Map<String, Object> features) {
        List<String> alerts = new ArrayList<>();
        if (mapper.countSubmitToday(teacherId, studentId) == 0) {
            alerts.add("今日暂无新提交，图表会随真实使用自动填充");
        }
        if (toLong(features.get("online")) == 0) {
            alerts.add("当前没有在线用户，实时指标为 0 属正常现象");
        }
        return alerts;
    }

    private String roleName(String role) {
        return switch (role) {
            case "ADMIN" -> "管理员";
            case "TEACHER" -> "教师";
            default -> "学生";
        };
    }

    private String scopeLabel(String role, Long teacherId, Long studentId, String demoNote) {
        String prefix = demoNote == null ? "" : demoNote + " · ";
        return switch (role) {
            case "ADMIN" -> "全校数据";
            case "TEACHER" -> prefix + "教师 ID " + teacherId + " 名下实训";
            default -> prefix + "学生 ID " + studentId + " 的学习数据";
        };
    }

    private record CacheEntry(long at, Map<String, Object> data) {
    }
}
