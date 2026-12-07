package org.example.backend.search;

import org.example.backend.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 搜索日志：记录"谁、什么时候、搜了什么、命中多少"。
 *
 * 两个设计点：
 * 1) 异步写。日志是旁路数据，绝不能因为它慢了把搜索拖慢；用一个单线程池排队写。
 * 2) 落在 ES 独立的 log 索引，不新建 MySQL 表——不改队友的库结构，也不占业务库 IO。
 * 顺带还白拿两个功能：热词榜（terms 聚合）、运营看板（最近搜索记录）。
 */
@Service
public class SearchLogService {

    private static final Logger log = LoggerFactory.getLogger(SearchLogService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final EsClient es;

    /** 单线程足够：日志量小、顺序写更省资源；线程设为 daemon，不阻塞 JVM 退出 */
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "search-log-writer");
        t.setDaemon(true);
        return t;
    });

    public SearchLogService(EsClient es) {
        this.es = es;
    }

    /** 记一条搜索日志（调用方不等待结果） */
    public void record(String keyword, LoginUser user, String type, Map<String, Object> result) {
        if (!es.enabled() || keyword == null || keyword.isBlank()) return;

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("kw", keyword.trim());
        doc.put("userId", user == null ? null : user.getUserId());
        doc.put("role", user == null ? "ANON" : user.getRoleCode());
        doc.put("type", type == null || type.isBlank() ? "all" : type);
        doc.put("total", result == null ? 0 : result.getOrDefault("total", 0));
        doc.put("took", result == null ? 0 : result.getOrDefault("took", 0));
        doc.put("hit", result != null && ((Number) result.getOrDefault("total", 0)).longValue() > 0);
        doc.put("ts", LocalDateTime.now().format(TS));

        try {
            pool.submit(() -> {
                try {
                    es.indexLog(doc);
                } catch (Exception e) {
                    log.debug("搜索日志写入失败：{}", e.getMessage());   // 日志失败绝不影响搜索
                }
            });
        } catch (Exception e) {
            log.debug("搜索日志任务提交失败：{}", e.getMessage());
        }
    }

    /** 近 7 天热词榜 */
    public List<Map<String, Object>> hot(int size) {
        return es.hotKeywords(Math.max(1, Math.min(size, 20)));
    }

    /** 最近搜索记录（管理员看板用） */
    public List<Map<String, Object>> recent(int size) {
        return es.recentLogs(Math.max(1, Math.min(size, 50)));
    }
}