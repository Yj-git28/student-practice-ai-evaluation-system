package org.example.backend.analytics;

import org.example.backend.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 用户行为采集（题目要求的第 2 点）+ 实时特征投喂。
 *
 * 落库统一走队友那张 sys_behavior_event（团队唯一的行为事件表），本模块只补三列：
 *   keyword / duration_ms / target_role —— 他的表原本压不出热词榜和停留时长。
 *
 * 避免口径冲突的分工：
 *   我们的写入带本地时间（event_time = 前端毫秒时间戳转本地时区），大屏的"近 30 分钟"靠它；
 *   队友的 utils/behavior.js 也会记一份 PAGE_VIEW（他的页面浏览 + 接口成功率审计），
 *   但他的前端发的是 UTC ISO 串（toISOString），落库后比本地时间早 8 小时，
 *   直接拿来算"最近 N 分钟"会整段错位，所以大屏不依赖他那份，自己照常记。
 *   他的统计接口按 COUNT(DISTINCT user_id) 算活跃，多一份页面浏览不会让他的数字翻倍。
 *   等他修了时间戳（或改成传本地时间），我们这份可以去掉，只留一条链路。
 *
 * 实时特征始终写 Redis 滑动窗口，供大屏秒级读取；Redis 失败不影响落库，反之亦然。
 *
 * 写入用批量 SQL（一次往返插多行）：共享库在另一台机器上，单条 INSERT 往返约 300ms，
 * 逐条写 20 条要 6 秒，前端 keepalive 请求早断了；批量写 20 条只花一次往返。
 *
 * 单次请求最多收 50 条，防止前端 bug 或恶意刷接口把表写爆。
 */
@Service
public class BehaviorService {

    private static final Logger log = LoggerFactory.getLogger(BehaviorService.class);
    private static final int MAX_PER_REQUEST = 50;
    /** 批量插入的行数上限，避免单条 SQL 过大 */
    private static final int BATCH_SIZE = 100;

    private final AnalyticsMapper mapper;
    private final RealtimeFeatureService realtime;

    public BehaviorService(AnalyticsMapper mapper, RealtimeFeatureService realtime) {
        this.mapper = mapper;
        this.realtime = realtime;
    }

    public int report(LoginUser user, BehaviorReportRequest req) {
        if (req == null || req.events() == null || req.events().isEmpty()) return 0;

        long now = System.currentTimeMillis();
        List<BehaviorEventDTO> valid = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();

        for (BehaviorEventDTO e : req.events()) {
            if (e == null || e.eventType() == null || e.eventType().isBlank()) continue;
            if (valid.size() >= MAX_PER_REQUEST) break;
            long ts = e.ts() == null ? now : clampTs(e.ts(), now);
            valid.add(e);
            // 实时窗口：所有事件都进，PAGE_VIEW 也在里面，否则在线人数会掉
            realtime.record(user.getUserId(), user.getRoleCode(), e, ts);

            rows.add(new Object[]{
                    user.getUserId(), user.getRoleCode(), trunc(e.eventType(), 32), trunc(e.page(), 255),
                    trunc(e.targetType(), 32), e.targetId(), trunc(e.keyword(), 64), e.durationMs(),
                    trunc(e.extra(), 512), trunc(req.clientId(), 64), new Timestamp(ts)
            });
        }
        if (valid.isEmpty()) return 0;

        int accepted = writeRows(rows);
        log.debug("[analytics] 行为入库 accepted={} total={}", accepted, valid.size());
        return accepted;
    }

    /** 先批量写；整批失败再逐条重试，避免一条脏数据把整批 20 条都丢掉 */
    private int writeRows(List<Object[]> rows) {
        if (rows.isEmpty()) return 0;
        try {
            return mapper.insertEvents(rows);
        } catch (Exception batchEx) {
            log.debug("[analytics] 批量入库失败，转逐条重试：{}", batchEx.getMessage());
        }

        int accepted = 0;
        for (Object[] r : rows) {
            try {
                mapper.insertEvents(java.util.Collections.singletonList(r));
                accepted++;
            } catch (Exception ex) {
                log.debug("[analytics] 行为事件入库失败：{}", ex.getMessage());
            }
        }
        return accepted;
    }

    /**
     * 演示数据生成器：造一批"过去 30 分钟内"的行为，让大屏一打开就有波形。
     * 明确标记 extra=demo，答辩时可以说明这些是演示数据、不是伪造业务结果。
     */
    public Map<String, Object> seed(int count) {
        int total = Math.max(10, Math.min(count, 500));
        List<Map<String, Object>> users = mapper.sampleUsers(12);
        List<Map<String, Object>> trainings = mapper.sampleTrainings(5);
        if (users.isEmpty()) {
            return Map.of("ok", false, "msg", "库里没有可用用户，无法生成演示数据");
        }

        long now = System.currentTimeMillis();
        String[] pages = {"/training/list", "/training/submit", "/ai-check", "/evaluation", "/screen"};
        String[] keywords = {"数据库", "实训", "缓存", "Java", "评分", "报告"};

        List<Object[]> rows = new ArrayList<>(total);
        List<Long> heatTrainingIds = new ArrayList<>(total);
        List<String> heatKeywords = new ArrayList<>(total);
        List<String> types = new ArrayList<>(total);

        for (int i = 0; i < total; i++) {
            Map<String, Object> u = users.get(ThreadLocalRandom.current().nextInt(users.size()));
            Long userId = Long.valueOf(String.valueOf(u.get("userId")));
            String roleCode = String.valueOf(u.get("roleCode"));
            // 均匀铺在最近 30 分钟内
            long ts = now - ThreadLocalRandom.current().nextLong(0, 30 * 60 * 1000L);

            int dice = ThreadLocalRandom.current().nextInt(100);
            String type;
            String page;
            String keyword = null;
            Long targetId = null;
            String targetType = null;
            if (dice < 55) {
                type = "page_view";
                page = pages[ThreadLocalRandom.current().nextInt(pages.length)];
            } else if (dice < 75) {
                type = "view_training";
                page = "/training/list";
                targetType = "training";
                if (!trainings.isEmpty()) {
                    targetId = Long.valueOf(String.valueOf(
                            trainings.get(ThreadLocalRandom.current().nextInt(trainings.size())).get("id")));
                }
            } else if (dice < 90) {
                type = "search";
                page = "/training/list";
                keyword = keywords[ThreadLocalRandom.current().nextInt(keywords.length)];
            } else {
                type = "click";
                page = "/evaluation";
            }

            rows.add(new Object[]{
                    userId, roleCode, type, page, targetType, targetId, keyword,
                    ThreadLocalRandom.current().nextInt(1, 9) * 1000, "demo", "seed", new Timestamp(ts)
            });
            types.add(type);
            heatTrainingIds.add(targetId);
            heatKeywords.add(keyword);
        }

        int ok = writeSeedRows(rows, types, heatTrainingIds, heatKeywords);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("generated", ok);
        out.put("msg", "已生成 " + ok + " 条演示行为（extra=demo），刷新大屏即可看到曲线");
        return out;
    }

    /** 分块批量写演示数据，同时把同一批事件推进 Redis 实时窗口 */
    private int writeSeedRows(List<Object[]> rows, List<String> types,
                              List<Long> trainingIds, List<String> keywords) {
        int ok = 0;
        for (int from = 0; from < rows.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, rows.size());
            List<Object[]> chunk = rows.subList(from, to);
            try {
                ok += mapper.insertEvents(chunk);
            } catch (Exception ex) {
                log.debug("[analytics] 演示数据批量写入失败：{}", ex.getMessage());
                continue;
            }
            for (int i = from; i < to; i++) {
                BehaviorEventDTO e = new BehaviorEventDTO(types.get(i), null, null,
                        trainingIds.get(i), keywords.get(i), null, "demo", ((Timestamp) rows.get(i)[10]).getTime());
                realtime.record((Long) rows.get(i)[0], (String) rows.get(i)[1], e,
                        ((Timestamp) rows.get(i)[10]).getTime());
            }
        }
        return ok;
    }

    /** 时间戳容错：不允许未来时间，最多回溯 24 小时，防止前端时钟错乱把窗口算歪 */
    private long clampTs(long ts, long now) {
        long min = now - 24 * 3600 * 1000L;
        if (ts > now) return now;
        return Math.max(ts, min);
    }

    public List<Map<String, Object>> summary(int hours) {
        List<Map<String, Object>> raw = mapper.countsByType(hours);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : raw) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", row.get("type"));
            m.put("count", row.get("cnt"));
            out.add(m);
        }
        return out;
    }

    private static String trunc(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
