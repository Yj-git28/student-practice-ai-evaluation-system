package org.example.backend.analytics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 特征实时计算（题目要求的第 3 点）。
 *
 * 核心思想：不用离线跑批，用 Redis 的有序集合（ZSet）做滑动窗口。
 *   ZSet 的 score 存事件发生的毫秒时间戳，member 存"谁/什么"。
 *   每次读之前先用 ZREMRANGEBYSCORE 把窗口外的老数据删掉，
 *   再用 ZCARD / ZCOUNT 得到"最近 N 分钟"的精确值。
 *
 * 三条实时特征：
 *   1) 在线人数      —— 最近 120 秒有 page_view 的去重用户数
 *   2) 事件速率      —— 最近 60 秒某类事件条数（提交/搜索/点击）
 *   3) 热度榜        —— 最近 30 分钟被访问最多的实训、被搜最多的关键词
 *
 * 为什么不用 MySQL 算：这些指标每秒都在查、每秒都在变，
 * 每次都 GROUP BY 全表扫描会拖垮数据库；Redis 内存里 O(logN) 就能出结果。
 * MySQL 只存明细（behavior_event），Redis 只存窗口，职责分开。
 */
@Service
public class RealtimeFeatureService {

    private static final Logger log = LoggerFactory.getLogger(RealtimeFeatureService.class);

    private static final String K_ACTIVE = "rt:active";
    private static final String K_EVENT = "rt:ev:";
    private static final String K_HEAT_TRAINING = "rt:heat:training";
    private static final String K_HEAT_KEYWORD = "rt:heat:kw";

    /** 在线判定窗口：2 分钟内有过页面行为 */
    public static final int ACTIVE_WINDOW_SEC = 120;
    /** 速率窗口：1 分钟 */
    public static final int RATE_WINDOW_SEC = 60;
    /** 热度窗口：30 分钟 */
    public static final int HEAT_WINDOW_SEC = 1800;

    private final StringRedisTemplate redis;
    private final AtomicLong seq = new AtomicLong();

    public RealtimeFeatureService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /* ==================== 写入窗口 ==================== */

    public void record(Long userId, String roleCode, BehaviorEventDTO e, long nowMs) {
        try {
            // 1) 活跃度：同一用户重复写只是更新 score，ZCARD 仍是 1，天然去重
            if (userId != null) {
                redis.opsForZSet().add(K_ACTIVE, String.valueOf(userId), nowMs);
                redis.expire(K_ACTIVE, Duration.ofMinutes(10));
            }

            String type = e.eventType() == null ? "unknown" : e.eventType();

            // 2) 事件速率：每个事件一个独立 member，计数就是 ZCOUNT
            String evKey = K_EVENT + type;
            redis.opsForZSet().add(evKey, nowMs + ":" + seq.incrementAndGet(), nowMs);
            redis.expire(evKey, Duration.ofMinutes(10));

            // 3) 训练热度：member 用 "id|序号"，读的时候按 | 前面聚合
            if ("view_training".equals(type) || "submit".equals(type)) {
                Long tid = e.targetId();
                if (tid != null) {
                    redis.opsForZSet().add(K_HEAT_TRAINING, tid + "|" + seq.incrementAndGet(), nowMs);
                    redis.expire(K_HEAT_TRAINING, Duration.ofMinutes(40));
                }
            }

            // 4) 关键词热度
            if ("search".equals(type)) {
                String kw = e.keyword();
                if (kw != null && !kw.isBlank()) {
                    String clean = kw.trim();
                    if (clean.length() > 32) clean = clean.substring(0, 32);
                    redis.opsForZSet().add(K_HEAT_KEYWORD, clean + "|" + seq.incrementAndGet(), nowMs);
                    redis.expire(K_HEAT_KEYWORD, Duration.ofMinutes(40));
                }
            }
        } catch (Exception ex) {
            // Redis 挂了不能影响埋点入库，只记日志
            log.debug("[analytics] 实时特征写入失败：{}", ex.getMessage());
        }
    }

    /* ==================== 读取特征 ==================== */

    public long onlineUsers() {
        try {
            prune(K_ACTIVE, ACTIVE_WINDOW_SEC);
            Long n = redis.opsForZSet().zCard(K_ACTIVE);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    public long eventsLastMinute(String type) {
        try {
            String key = K_EVENT + type;
            long now = System.currentTimeMillis();
            Long n = redis.opsForZSet().count(key, now - RATE_WINDOW_SEC * 1000L, now);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    public long totalEventsLastMinute() {
        long sum = 0;
        for (String t : List.of("page_view", "search", "submit", "review", "view_training", "click")) {
            sum += eventsLastMinute(t);
        }
        return sum;
    }

    /** 近 30 分钟热度最高的实训：[{id, value}] */
    public List<Map<String, Object>> hotTrainings(int limit) {
        return topByPrefix(K_HEAT_TRAINING, limit, true);
    }

    /** 近 30 分钟热词：[{kw, count}] */
    public List<Map<String, Object>> hotKeywords(int limit) {
        List<Map<String, Object>> raw = topByPrefix(K_HEAT_KEYWORD, limit, false);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kw", m.get("id"));
            item.put("count", m.get("value"));
            out.add(item);
        }
        return out;
    }

    /**
     * 通用聚合：member 形如 "前缀|序号"，按前缀合并计数后取 TopN。
     * 不能直接用 ZINCRBY 累加，因为那样 score 就不是时间戳了，
     * 就没法按时间滑动删老数据——这是用"多 member + 读时聚合"换来的正确性。
     */
    private List<Map<String, Object>> topByPrefix(String key, int limit, boolean numericId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            prune(key, HEAT_WINDOW_SEC);
            Set<ZSetOperations.TypedTuple<String>> tuples = redis.opsForZSet().rangeWithScores(key, 0, -1);
            if (tuples == null || tuples.isEmpty()) return out;

            Map<String, Long> counter = new LinkedHashMap<>();
            for (ZSetOperations.TypedTuple<String> t : tuples) {
                String member = t.getValue();
                if (member == null) continue;
                int idx = member.lastIndexOf('|');
                String id = idx > 0 ? member.substring(0, idx) : member;
                counter.merge(id, 1L, Long::sum);
            }

            List<Map.Entry<String, Long>> sorted = new ArrayList<>(counter.entrySet());
            sorted.sort(Comparator.comparingLong((Map.Entry<String, Long> en) -> en.getValue()).reversed());

            for (int i = 0; i < sorted.size() && i < limit; i++) {
                Map.Entry<String, Long> en = sorted.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", numericId ? safeLong(en.getKey()) : en.getKey());
                item.put("value", en.getValue());
                out.add(item);
            }
        } catch (Exception e) {
            log.debug("[analytics] 热度聚合失败：{}", e.getMessage());
        }
        return out;
    }

    /** 当前所有实时特征的快照，供大屏和落库复用 */
    public Map<String, Object> features() {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("online", onlineUsers());
        f.put("eventsPerMin", totalEventsLastMinute());
        f.put("submitPerMin", eventsLastMinute("submit"));
        f.put("searchPerMin", eventsLastMinute("search"));
        f.put("hotTrainings", hotTrainings(5));
        f.put("hotKeywords", hotKeywords(6));
        return f;
    }

    /** 把这一分钟的实时指标写进 MySQL，用于事后回看（每分钟只写一次） */
    public void persistMinute(AnalyticsMapper mapper) {
        try {
            java.sql.Timestamp bucket = java.sql.Timestamp.valueOf(
                    java.time.LocalDateTime.now().withSecond(0).withNano(0));
            mapper.upsertMinuteFeature(bucket, "online", onlineUsers());
            mapper.upsertMinuteFeature(bucket, "events", totalEventsLastMinute());
            mapper.upsertMinuteFeature(bucket, "submit", eventsLastMinute("submit"));
            mapper.upsertMinuteFeature(bucket, "search", eventsLastMinute("search"));
        } catch (Exception e) {
            log.debug("[analytics] 分钟特征落库失败：{}", e.getMessage());
        }
    }

    private void prune(String key, int windowSec) {
        long cutoff = System.currentTimeMillis() - windowSec * 1000L;
        redis.opsForZSet().removeRangeByScore(key, 0, cutoff);
    }

    private static Long safeLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
